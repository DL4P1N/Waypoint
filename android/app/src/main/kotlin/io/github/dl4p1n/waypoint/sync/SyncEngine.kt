package io.github.dl4p1n.waypoint.sync

import android.util.Log
import io.github.dl4p1n.waypoint.data.sync.SyncStore
import java.io.Closeable
import java.security.cert.CertificateException
import java.util.concurrent.CopyOnWriteArrayList
import java.time.Instant
import javax.net.ssl.SSLException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** Finds listeners on the home network by mDNS (docs/sync-design.md 2.2). The phone's one is NsdFinder. */
fun interface Finder {
  /** Listeners of _waypoint-sync._tcp whose TXT [key] is [value]: g= for a group's PCs, t= for a typed code. */
  suspend fun find(key: String, value: String, timeoutMs: Long): List<Endpoint>
}

/** What the Sync section shows. */
data class SyncStatus(
  val state: PairState,
  val pcName: String?,
  val syncedAt: Long?,
  val throughServer: Boolean,
  val problem: String?,
  val clockNote: Long?,
  val busy: Boolean = false,
)

/** How pairing ended: paired with the PC by its name, or the words for what went wrong. */
sealed interface PairOutcome {
  data class Paired(val pcName: String) : PairOutcome

  data class Problem(val words: String) : PairOutcome
}

/** The parts of the phone's database sync needs beyond [SyncStore]: turning the change log on, and whose it is. */
interface SyncData {
  val store: SyncStore

  /** Turns the change log on for this phone's device id, the first time it pairs (RoomSyncStore.turnOn). */
  suspend fun turnOn(now: Instant)

  /** The 8 hex device part the database's clock row has, or null while the change log is off. */
  suspend fun clockDevice(): String?
}

/**
 * The phone's side of PC sync, start to end: pairing from a QR or a typed code, sessions with the PC (and later the
 * server) in the order of tries, what each one says, and Stop syncing. While the phone isn't paired, it makes no
 * socket and never asks for the network service discovery manager: [connector] and [finder] aren't touched.
 */
class SyncEngine(
  private val identity: SyncIdentityFile,
  private val data: SyncData,
  private val connector: Connector,
  private val finder: () -> Finder,
  private val reach: () -> NetworkReach,
  private val now: () -> Instant,
  private val phoneName: () -> String,
  private val app: String,
  /** The app schedules background syncs once paired, and stops them when sync stops. */
  private val onPaired: () -> Unit = {},
  private val onStopped: () -> Unit = {},
  private val findMs: Long = 3_000,
) {
  private val lock = Mutex()
  private val client get() = SyncClient(data.store, now, app, log = { Log.w("WaypointSync", it) })
  private val _status = MutableStateFlow(SyncStatus(PairState.UNPAIRED, null, null, false, null, null))
  val status: StateFlow<SyncStatus> = _status

  /** Works out where the phone stands, and says so. Reads files and the database, so call it off the main thread. */
  suspend fun refresh(): SyncStatus {
    val state = pairState()
    val next =
      SyncStatus(
        state = state,
        pcName = identity.peerName,
        syncedAt = identity.syncedAt.takeIf { state == PairState.PAIRED },
        throughServer = identity.syncedWith != null && identity.syncedWith != identity.peer,
        problem = if (state == PairState.RESTORED) "restored" else identity.problem,
        clockNote = identity.clockNote.takeIf { state == PairState.PAIRED },
        busy = _status.value.busy,
      )
    _status.value = next
    return next
  }

  /**
   * Paired: the identity has a device id and a key that opens here, and the database's change log is this phone's.
   * Restored (2.9): a key that can't be opened, a change log from another device id, or a database that has synced
   * with no identity file beside it.
   */
  suspend fun pairState(): PairState {
    val device = identity.device
    val clock = data.clockDevice()
    if (device != null && identity.hasKey) {
      if (identity.deviceKey() == null) return PairState.RESTORED
      if (clock != null && clock != device.take(8)) return PairState.RESTORED
      return PairState.PAIRED
    }
    if (!identity.exists && clock != null) return PairState.RESTORED
    return PairState.UNPAIRED
  }

  /** One sync with the PC, or the server when the PC can't be reached. Does nothing unless the phone is paired. */
  suspend fun syncNow(): SyncStatus =
    lock.withLock {
      if (pairState() != PairState.PAIRED) return@withLock refresh()
      busy(true)
      try {
        withContext(Dispatchers.IO) { syncPaired() }
      } finally {
        busy(false)
      }
      refresh()
    }

  private suspend fun syncPaired() {
    val credentials = identity.credentials() ?: return
    if (data.clockDevice() == null) data.turnOn(now())
    val members = identity.members ?: return
    val listeners = members.listeners.sortedBy { if (it.id == identity.peer) 0 else 1 }
    var reachedAny = false
    for (listener in listeners) {
      val pins = listener.pins.mapNotNull(B64::decode)
      if (pins.isEmpty()) continue
      val last = identity.lastGood.takeIf { listener.id == identity.peer }
      val net = reach()
      var found: List<Endpoint>? = null
      val tried = HashSet<Endpoint>()
      // Last good first, then mDNS (only asked when the last one didn't answer), then the listed addresses.
      while (true) {
        val candidates = Addresses.order(last, found.orEmpty(), listener.endpoints, net).filter { it !in tried }
        val next = candidates.firstOrNull()
        if (next == null) {
          if (found == null && net.lan) {
            found = runCatching { finder().find("g", identity.group?.let(B64::decode)?.let(PairCrypto::groupHash) ?: "", findMs) }.getOrDefault(emptyList())
            continue
          }
          break
        }
        tried += next
        val channel = runCatching { connector.open(next, pins) {} }.getOrNull() ?: continue
        reachedAny = true
        val result = channel.use { client.sync(it, credentials, listener.id, members.version) }
        handle(result, listener, next)
        return
      }
    }
    if (!reachedAny) identity.setProblem("not_near")
  }

  private fun handle(result: SessionResult, listener: Member, endpoint: Endpoint) {
    when (result) {
      is SessionResult.Synced -> {
        if (listener.id == identity.peer) identity.setLastGood(endpoint)
        result.members?.let { if (it.version > (identity.members?.version ?: 0)) identity.setMembers(it) }
        identity.synced(now().toEpochMilli(), listener.id, result.clockApartMinutes)
      }
      is SessionResult.Refused ->
        if (SyncProblems.forgetsKey(result.reason)) {
          identity.forget(result.reason)
          onStopped()
        } else identity.setProblem(if (result.reason == "update" && (result.protocol ?: 0) > SyncMessages.PROTOCOL) "update_phone" else result.reason)
      is SessionResult.Failed -> identity.setProblem("failed")
    }
  }

  /**
   * The reminder hand-off's ask (docs/sync-design.md 3): sends ring with the reminders that just came due to each PC
   * it can reach, the one synced with last first, and returns the id of the first that answered pc, so its card shows
   * there. Null means ring on the phone: not paired, no PC reached, every PC said phone, a refusal, a bad answer, or
   * no answer within [withinMs]. It doesn't wait for a sync that's running, and tries no mDNS, which takes too long.
   */
  suspend fun ring(reminders: List<SyncMessages.Ringing>, withinMs: Long = ASK_MS): String? {
    if (reminders.isEmpty()) return null
    val question = SyncMessages.ring(reminders)
    return within(withinMs) { opened ->
      val paired = askable() ?: return@within null
      for (listener in paired.listeners) {
        val answer = askOne(paired, listener, question, opened) as? Answer.Rang ?: continue
        if (answer.answer == "pc") return@within listener.id
      }
      null
    }
  }

  /**
   * Whether a paired PC says it's in use, asked the hand-off's way: a ring that carries no reminders, so the PC only
   * answers (docs/sync-design.md 3). Bedtime asks it, since the PC shows its own bedtime stages from the same synced
   * settings. False when unpaired, unanswered within [withinMs], or nobody is at the PC.
   */
  suspend fun pcInUse(withinMs: Long = ASK_MS): Boolean {
    val question = SyncMessages.ring(emptyList())
    return within(withinMs) { opened ->
      val paired = askable() ?: return@within false
      for (listener in paired.listeners) {
        val answer = askOne(paired, listener, question, opened) as? Answer.Rang ?: continue
        if (answer.answer == "pc") return@within true
      }
      false
    } ?: false
  }

  /**
   * The 5-minute check: asks the PC that took the reminders what became of each card. Null when it can't be asked,
   * so the phone rings.
   */
  suspend fun check(pc: String, reminders: List<RingReminder>, withinMs: Long = ASK_MS): Answer.Checked? {
    if (reminders.isEmpty()) return null
    val question = SyncMessages.check(reminders)
    return within(withinMs) { opened ->
      val paired = askable() ?: return@within null
      val listener = paired.listeners.firstOrNull { it.id == pc } ?: return@within null
      (askOne(paired, listener, question, opened) as? Answer.Checked)?.takeIf { it.each.size == reminders.size }
    }
  }

  private class Askable(val credentials: Credentials, val members: Members, val listeners: List<Member>)

  private suspend fun askable(): Askable? {
    if (pairState() != PairState.PAIRED) return null
    val credentials = identity.credentials() ?: return null
    val members = identity.members ?: return null
    return Askable(credentials, members, members.listeners.sortedBy { if (it.id == identity.peer) 0 else 1 })
  }

  /** One listener asked one question: the address that worked last, then its listed ones, until one answers. */
  private suspend fun askOne(paired: Askable, listener: Member, question: JsonObject, opened: MutableList<Closeable>): Answer? {
    val pins = listener.pins.mapNotNull(B64::decode)
    if (pins.isEmpty()) return null
    val last = identity.lastGood.takeIf { listener.id == identity.peer }
    for (endpoint in Addresses.order(last, emptyList(), listener.endpoints, reach())) {
      val channel = runCatching { connector.open(endpoint, pins) {} }.getOrNull() ?: continue
      opened += channel
      return channel.use { runCatching { client.ask(it, paired.credentials, listener.id, paired.members.version, question) }.getOrNull() }
    }
    return null
  }

  /**
   * Runs blocking network work off the caller, and gives up after [ms]: the caller gets null at once, and whatever
   * the work had opened is closed so its thread stops too.
   */
  private suspend fun <T> within(ms: Long, block: suspend (MutableList<Closeable>) -> T?): T? {
    val opened = CopyOnWriteArrayList<Closeable>()
    val work = askScope.async { block(opened) }
    return try {
      withTimeoutOrNull(ms) { runCatching { work.await() }.getOrNull() }
    } finally {
      if (!work.isCompleted) {
        work.cancel()
        opened.forEach { runCatching { it.close() } }
      }
    }
  }

  private val askScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** Pairs with the PC that made the QR, then runs the first sync on the same connection. */
  suspend fun pair(invite: PairInvite): PairOutcome =
    lock.withLock {
      busy(true)
      try {
        pairWith(invite)
      } finally {
        busy(false)
      }
    }

  private suspend fun pairWith(invite: PairInvite): PairOutcome =
      withContext(Dispatchers.IO) {
        val net = reach()
        val listed = invite.addresses.map { Endpoint(it, invite.port) }
        // Pairing tries every address in the code; the reach only sets the order.
        val ordered = Addresses.order(null, emptyList(), listed, net) + listed
        var wrongPin = false
        for (endpoint in ordered.distinct()) {
          val channel =
            try {
              connector.open(endpoint, listOf(invite.fingerprint)) {}
            } catch (e: Exception) {
              if (isPinFailure(e)) wrongPin = true
              continue
            }
          return@withContext channel.use { finishPairing(it, invite.key, invite.id, invite.group, invite.fingerprint, endpoint, invite.name) }
        }
        if (!wrongPin) {
          // The addresses in the code didn't answer: mDNS may know where the PC is now.
          for (endpoint in runCatching { finder().find("g", PairCrypto.groupHash(invite.group), findMs) }.getOrDefault(emptyList())) {
            val channel = runCatching { connector.open(endpoint, listOf(invite.fingerprint)) {} }.getOrNull() ?: continue
            return@withContext channel.use { finishPairing(it, invite.key, invite.id, invite.group, invite.fingerprint, endpoint, invite.name) }
          }
        }
        PairOutcome.Problem(if (wrongPin) SyncWords.WRONG_PC else SyncWords.UNREACHABLE)
      }

  /**
   * Pairs with a typed code: finds the PC by mDNS (TXT t=), learns its certificate on a first connection that the
   * phone ends itself, connects again pinned to it, and proves the code over that pin. The PC checks the pin inside
   * the proof against its own certificate, so a stranger in between is caught.
   */
  suspend fun pairTyped(code: ByteArray): PairOutcome =
    lock.withLock {
      busy(true)
      try {
        pairWithTyped(code)
      } finally {
        busy(false)
      }
    }

  private suspend fun pairWithTyped(code: ByteArray): PairOutcome =
      withContext(Dispatchers.IO) {
        val typed = PairCrypto.typed(code)
        val found = runCatching { finder().find("t", typed.find, findMs) }.getOrDefault(emptyList())
        for (endpoint in found) {
          var seen: ByteArray? = null
          runCatching { connector.open(endpoint, emptyList()) { seen = it }.close() }
          val pin = seen ?: continue
          val channel = runCatching { connector.open(endpoint, listOf(pin)) {} }.getOrNull() ?: continue
          return@withContext channel.use { finishPairing(it, typed.key, typed.id, ByteArray(0), pin, endpoint, null) }
        }
        PairOutcome.Problem(SyncWords.UNREACHABLE)
      }

  private suspend fun finishPairing(channel: MessageChannel, key: ByteArray, id: ByteArray, group: ByteArray, pin: ByteArray, endpoint: Endpoint, name: String?): PairOutcome {
    val credentials = Credentials(PairCrypto.newDeviceId(), PairCrypto.random(32))
    val result = client.pair(channel, PairAttempt(key, id, group, pin, credentials, phoneName()))
    val paired =
      when (result) {
        is PairResult.Paired -> result
        is PairResult.Refused -> return PairOutcome.Problem(SyncProblems.words(result.reason, name ?: SyncWords.YOUR_PC, result.protocol))
        PairResult.WrongPc -> return PairOutcome.Problem(SyncWords.WRONG_PC)
        is PairResult.Failed -> return PairOutcome.Problem(SyncWords.UNREACHABLE)
      }
    val pc = paired.members.listeners.firstOrNull { listener -> listener.pins.any { B64.decode(it)?.let { p -> PairCrypto.same(p, pin) } == true } } ?: paired.members.find(paired.members.admin)
    val peer = pc?.id ?: paired.members.admin
    identity.savePairing(credentials.device, credentials.key, paired.group, peer, paired.members, endpoint)
    data.turnOn(now())
    onPaired()
    val first = client.sync(channel, credentials, peer, paired.members.version)
    handle(first, pc ?: Member(peer, name ?: "", "pc", null, emptyList(), emptyList(), null, false), endpoint)
    refresh()
    return PairOutcome.Paired(pc?.name ?: name ?: SyncWords.YOUR_PC)
  }

  /** Stop syncing: tells the PC if it can be reached, then forgets the key and the member list. The data stays. */
  suspend fun stop() {
    lock.withLock {
      withContext(Dispatchers.IO) {
        val credentials = identity.credentials()
        val peer = identity.peer
        val member = peer?.let { identity.members?.find(it) }
        val endpoint = identity.lastGood
        if (credentials != null && member != null && endpoint != null) {
          val pins = member.pins.mapNotNull(B64::decode)
          runCatching { connector.open(endpoint, pins) {}.use { client.leave(it, credentials, member.id, identity.members?.version ?: 0) } }
        }
        identity.forget()
        identity.resetCursors()
      }
      onStopped()
    }
    refresh()
  }

  @Volatile private var quietUntil = 0L

  /** True while a sync runs and for 3 seconds after, so the changes it merged in don't start another sync. */
  fun quiet(): Boolean = _status.value.busy || System.currentTimeMillis() < quietUntil

  private fun busy(on: Boolean) {
    if (!on) quietUntil = System.currentTimeMillis() + 3_000
    _status.value = _status.value.copy(busy = on)
  }

  companion object {
    /** The whole hand-off ask, connecting included (docs/sync-design.md 3). */
    const val ASK_MS = 3_000L
  }

  private fun isPinFailure(e: Throwable): Boolean {
    var cause: Throwable? = e
    while (cause != null) {
      if (cause is CertificateException) return true
      cause = cause.cause
    }
    return e is SSLException && e.message?.contains("pinned") == true
  }
}
