package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.Addresses
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.PairInvite
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** What the Sync section shows. */
data class SyncStatus(
  val state: PairState,
  val pcName: String?,
  val syncedAt: Long?,
  val problem: String?,
  val clockNote: Long?,
  val busy: Boolean = false,
  /** A new pairing found settings set differently on the two, and waits to hear whose to keep ([SyncEngine.keepSettings]). */
  val settingsQuestion: Boolean = false,
)

/** How pairing ended: paired with the PC by its name, or the words for what went wrong. */
sealed interface PairOutcome {
  data class Paired(val pcName: String) : PairOutcome

  data class Problem(val words: String) : PairOutcome
}

/** The parts of the phone's database sync needs beyond [SyncStore]: turning the change log on, and whose it is. */
interface SyncData {
  val store: SyncStore

  /** Turns the change log on for this phone's device id, the first time it pairs ([RoomSyncStore.turnOn]). */
  suspend fun turnOn(now: Instant)

  /** The 8 hex device part the database's clock row has, or null while the change log is off. */
  suspend fun clockDevice(): String?

  /**
   * The newest change made on this phone ([RoomSyncStore.localChangeSeq]), or null where it isn't kept. What a merge
   * wrote carries the peer's via and doesn't move it.
   */
  suspend fun localChangeSeq(): Long? = null

  /**
   * Puts a clock row more than a day past [now] back to now and stamps this phone's changes made meanwhile again
   * (docs/design/sync-design.md 2.8, [RoomSyncStore.fixClockAhead]). Returns whether it did.
   */
  suspend fun fixClockAhead(now: Instant): Boolean = false
}

/**
 * The phone's side of PC sync, start to end: pairing from a QR or a typed code, sessions with the PC in the order of
 * tries, what each one says, and Stop syncing. While the phone isn't paired, it makes no socket and never looks for
 * the PC on the network: [connector] and [finder] aren't touched. Shared by both phones; each gives its own
 * [Connector], [Finder] and [KeyBox] (behind [identity]).
 */
class SyncEngine(
  private val identity: SyncIdentityFile,
  private val data: SyncData,
  private val connector: Connector,
  private val finder: () -> Finder,
  private val reach: () -> NetworkReach,
  private val now: () -> Instant,
  /** What the PC lists this phone as. Suspends, so a phone that must read it on its main thread can. */
  private val phoneName: suspend () -> String,
  private val app: String,
  /** The app schedules background syncs once paired, and stops them when sync stops. */
  private val onPaired: () -> Unit = {},
  private val onStopped: () -> Unit = {},
  private val findMs: Long = 3_000,
  /** Hears of records skipped because they can't be read, without their values. */
  private val log: (String) -> Unit = {},
  /** Where the network and database work runs, off the caller. */
  private val io: CoroutineDispatcher = Dispatchers.IO,
) {
  private val lock = Mutex()
  private val client get() = SyncClient(data.store, now, app, log = log)
  private val _status = MutableStateFlow(SyncStatus(PairState.UNPAIRED, null, null, null, null))
  val status: StateFlow<SyncStatus> = _status

  /** Works out where the phone stands, and says so. Reads files and the database, so call it off the main thread. */
  suspend fun refresh(): SyncStatus {
    val state = pairState()
    val next =
      SyncStatus(
        state = state,
        pcName = identity.peerName,
        syncedAt = identity.syncedAt.takeIf { state == PairState.PAIRED },
        problem = if (state == PairState.RESTORED) "restored" else identity.problem,
        clockNote = identity.clockNote.takeIf { state == PairState.PAIRED },
        busy = _status.value.busy,
        settingsQuestion = state == PairState.PAIRED && identity.settingsChoice == SettingsChoice.ASK,
      )
    _status.value = next
    return next
  }

  /**
   * Paired: the identity has a device id and a key that opens here, and the database's change log is this phone's.
   * A key that can't be read right now ([KeyUnavailable]) still counts as paired; the sync itself waits for it.
   * Restored (2.9): a key that can't be opened, a change log from another device id, or a database that has synced
   * with no identity file beside it.
   */
  suspend fun pairState(): PairState {
    val device = identity.device
    val clock = data.clockDevice()
    if (device != null && identity.hasKey) {
      // A key that's there but locked right now (an iPhone before its first unlock) is still this phone's: not a restore.
      val opens = try {
        identity.deviceKey() != null
      } catch (_: KeyUnavailable) {
        true
      }
      if (!opens) return PairState.RESTORED
      if (clock != null && clock != device.take(8)) return PairState.RESTORED
      return PairState.PAIRED
    }
    if (!identity.exists && clock != null) return PairState.RESTORED
    return PairState.UNPAIRED
  }

  /** One sync with the PC. Does nothing unless the phone is paired. */
  suspend fun syncNow(): SyncStatus =
    lock.withLock {
      if (pairState() != PairState.PAIRED) return@withLock refresh()
      busy(true)
      var stopped = false
      try {
        stopped =
          withContext(io) {
            // Every change here up to this one is in the feed this sync reads.
            val before = changeSeqNow()
            syncPaired().also { if (before != null && before > sentThrough) sentThrough = before }
          }
      } finally {
        busy(false)
      }
      // The app hears of a stop only once the status says unpaired, so what it asks of the status is already true.
      refresh().also { if (stopped) onStopped() }
    }

  /**
   * Returns whether the PC's answer stopped syncing (the key is forgotten); [onStopped] is the caller's to call. A sync
   * that settles the settings question is followed by one more ([settledWithMoreToSend]), unless it is that one
   * ([follow] false).
   */
  private suspend fun syncPaired(follow: Boolean = true): Boolean {
    // A key that can't be read right now: skip this sync quietly, the next one tries again.
    val credentials = credentialsNow() ?: return false
    if (data.clockDevice() == null) {
      // Paired, and the database has no change log: it was damaged and the phone began again empty (2.9). Nobody is
      // asked whose settings to keep, and a question that was open is over: the PC's stay, like everything else it
      // has. Only a pairing whose first merge hasn't happened yet still looks first.
      if (identity.settingsChoice != SettingsChoice.CHECK) identity.setSettingsChoice(SettingsChoice.PC)
      data.turnOn(now())
    }
    // A clock that was set ahead and has been put right: the changes made meanwhile are stamped again, once, and the
    // phone says so after the sync.
    val clockFixed = data.fixClockAhead(now())
    val held = identity.settingsChoice
    val before = changeSeqNow()
    val members = identity.members ?: return false
    val listeners = members.listeners.sortedBy { if (it.id == identity.peer) 0 else 1 }
    var reachedAny = false
    val tries = Tries()
    for (listener in listeners) {
      // Local Network is off: every other address would wait and fail the same way.
      if (tries.denied) break
      val pins = listener.pins.mapNotNull(B64::decode)
      if (pins.isEmpty()) continue
      val last = identity.lastGood.takeIf { listener.id == identity.peer }
      val net = reach()
      var found: List<Endpoint>? = null
      val tried = HashSet<Endpoint>()
      // Last good first, then mDNS (only asked when the last one didn't answer), then the listed addresses.
      while (!tries.denied) {
        val candidates = Addresses.order(last, found.orEmpty(), listener.endpoints, net).filter { it !in tried }
        val next = candidates.firstOrNull()
        if (next == null) {
          if (found == null && net.lan) {
            found = tries.attempt { finder().find("g", identity.group?.let(B64::decode)?.let(PairCrypto::groupHash) ?: "", findMs) }.orEmpty()
            continue
          }
          break
        }
        tried += next
        val channel = tries.attempt { connector.open(next, pins) {} } ?: continue
        reachedAny = true
        val result = channel.use { client.sync(it, credentials, listener.id, members.version) }
        val stopped = handle(result, listener, next, clockFixed)
        return if (!stopped && follow && settledWithMoreToSend(held, before)) syncPaired(follow = false) else stopped
      }
    }
    if (!reachedAny) identity.setProblem(if (tries.denied) "local_network" else "not_near")
    return false
  }

  /** Keeps what a session's [result] says. Returns true when it forgot the key: the caller calls [onStopped] after refresh. */
  private fun handle(result: SessionResult, listener: Member, endpoint: Endpoint, clockFixed: Boolean = false): Boolean {
    when (result) {
      is SessionResult.Synced -> {
        if (listener.id == identity.peer) identity.setLastGood(endpoint)
        result.members?.let { if (it.version > (identity.members?.version ?: 0)) identity.setMembers(it) }
        identity.synced(now().toEpochMilliseconds(), listener.id, result.clockApartMinutes)
        if (clockFixed) identity.setProblem(SyncProblems.CLOCK_FIXED)
      }
      is SessionResult.Refused ->
        if (SyncProblems.forgetsKey(result.reason)) {
          identity.forget(result.reason)
          return true
        } else identity.setProblem(if (result.reason == "update" && (result.protocol ?: 0) > SyncMessages.PROTOCOL) "update_phone" else result.reason)
      is SessionResult.Failed -> identity.setProblem("failed")
    }
    return false
  }

  /**
   * Whether a sync that began with the settings question at [held] settled it, and so stamped the settings this phone
   * had held back: they are newer than [before], the newest change here when it began, and wait to be sent. One more
   * sync right away takes them to the PC, rather than the next change or the next quarter of an hour.
   */
  private suspend fun settledWithMoreToSend(held: String?, before: Long?): Boolean =
    held != null && identity.settingsChoice == null && before != null && (changeSeqNow() ?: 0L) > before

  /**
   * The answer to "Which settings do you want to keep?": the PC's ([fromPc]) or this phone's. It's kept beside the
   * database first, and the sync that follows settles it ([SettingsChoice]). With the PC out of reach it waits for the
   * next sync that gets through, and nothing is asked again.
   */
  suspend fun keepSettings(fromPc: Boolean): SyncStatus {
    // Under the lock, so a sync that's running ends as it began, with the question still open.
    lock.withLock {
      withContext(io) {
        if (identity.settingsChoice == SettingsChoice.ASK) identity.setSettingsChoice(if (fromPc) SettingsChoice.PC else SettingsChoice.PHONE)
        refresh()
      }
    }
    return syncNow()
  }

  /**
   * The reminder hand-off's ask (docs/design/sync-design.md 3): sends ring with the reminders that just came due to each PC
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
   * answers (docs/design/sync-design.md 3). Bedtime asks it, since the PC shows its own bedtime stages from the same synced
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

  /** The connections an ask has opened, so one cut off by its time limit can close them all. */
  private class Opened {
    private val lock = syncLock()
    private val channels = ArrayList<AutoCloseable>()

    fun add(channel: AutoCloseable) = lock.locked { channels += channel }

    fun closeAll() = lock.locked { channels.toList() }.forEach { runCatching { it.close() } }
  }

  private suspend fun askable(): Askable? {
    if (pairState() != PairState.PAIRED) return null
    val credentials = credentialsNow() ?: return null
    val members = identity.members ?: return null
    return Askable(credentials, members, members.listeners.sortedBy { if (it.id == identity.peer) 0 else 1 })
  }

  /** One listener asked one question: the address that worked last, then its listed ones, until one answers. */
  private suspend fun askOne(paired: Askable, listener: Member, question: JsonObject, opened: Opened): Answer? {
    val pins = listener.pins.mapNotNull(B64::decode)
    if (pins.isEmpty()) return null
    val last = identity.lastGood.takeIf { listener.id == identity.peer }
    for (endpoint in Addresses.order(last, emptyList(), listener.endpoints, reach())) {
      val channel = attempt { connector.open(endpoint, pins) {} } ?: continue
      opened.add(channel)
      return channel.use { attempt { client.ask(it, paired.credentials, listener.id, paired.members.version, question) } }
    }
    return null
  }

  /**
   * Runs network work off the caller, and gives up after [ms]: the caller gets null at once, and whatever the work had
   * opened is closed so it stops too.
   */
  private suspend fun <T> within(ms: Long, block: suspend (Opened) -> T?): T? {
    val opened = Opened()
    val work = askScope.async { block(opened) }
    return try {
      withTimeoutOrNull(ms.milliseconds) { runCatching { work.await() }.getOrNull() }
    } finally {
      if (!work.isCompleted) {
        work.cancel()
        opened.closeAll()
      }
    }
  }

  private val askScope = CoroutineScope(SupervisorJob() + io)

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
    withContext(io) {
      val net = reach()
      val listed = invite.addresses.map { Endpoint(it, invite.port) }
      // Pairing tries every address in the code; the reach only sets the order.
      val ordered = Addresses.order(null, emptyList(), listed, net) + listed
      val tries = Tries()
      for (endpoint in ordered.distinct()) {
        // Local Network is off: the other addresses would only wait and fail the same way.
        if (tries.denied) break
        pairAt(tries, endpoint, true, invite.key, invite.id, invite.group, invite.fingerprint, invite.name)?.let { return@withContext it }
      }
      if (!tries.wrongPin && !tries.denied) {
        // The addresses in the code didn't answer: mDNS may know where the PC is now.
        for (endpoint in tries.attempt { finder().find("g", PairCrypto.groupHash(invite.group), findMs) }.orEmpty()) {
          pairAt(tries, endpoint, true, invite.key, invite.id, invite.group, invite.fingerprint, invite.name)?.let { return@withContext it }
        }
      }
      PairOutcome.Problem(tries.problem())
    }

  /**
   * Pairs over a connection to [endpoint], or gives null when it can't be opened. A pairing whose answer never came
   * (the connection broke after the PC took the code) is asked once more on a new connection, as the same device with
   * the same key: the PC answers that again, and nothing is added there twice.
   */
  private suspend fun pairAt(tries: Tries, endpoint: Endpoint, countPin: Boolean, key: ByteArray, id: ByteArray, group: ByteArray, pin: ByteArray, name: String?): PairOutcome? {
    repeat(PAIR_ASKS) {
      val channel = tries.attempt(countPin) { connector.open(endpoint, listOf(pin)) {} } ?: return if (it == 0) null else PairOutcome.Problem(SyncWords.UNREACHABLE)
      channel.use { open -> finishPairing(open, key, id, group, pin, endpoint, name) }?.let { outcome -> return outcome }
    }
    return PairOutcome.Problem(SyncWords.UNREACHABLE)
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
    withContext(io) {
      val typed = PairCrypto.typed(code)
      val tries = Tries()
      val found = tries.attempt { finder().find("t", typed.find, findMs) }.orEmpty()
      for (endpoint in found) {
        if (tries.denied) break
        var seen: ByteArray? = null
        // The first connection is refused on purpose (nothing is pinned yet), so it isn't a wrong PC.
        tries.attempt(countPin = false) { connector.open(endpoint, emptyList()) { seen = it }.close() }
        val pin = seen ?: continue
        pairAt(tries, endpoint, false, typed.key, typed.id, ByteArray(0), pin, null)?.let { return@withContext it }
      }
      PairOutcome.Problem(if (tries.denied) SyncWords.LOCAL_NETWORK_OFF else SyncWords.UNREACHABLE)
    }

  /**
   * The device id and key of a pairing that hasn't finished, by the PC's certificate. The PC may already have taken
   * them (its answer got lost), so the next try with that PC, with this code or a new one, pairs as the same device
   * and takes that entry's place there rather than leaving it beside a new one. Only touched under [lock].
   */
  private val unfinished = HashMap<String, Credentials>()

  /** Null when the PC's answer never came, so the caller may ask again. */
  private suspend fun finishPairing(channel: MessageChannel, key: ByteArray, id: ByteArray, group: ByteArray, pin: ByteArray, endpoint: Endpoint, name: String?): PairOutcome? {
    val pinned = B64.encode(pin)
    val credentials = unfinished.getOrPut(pinned) { Credentials(PairCrypto.newDeviceId(), PairCrypto.random(32)) }
    val result = client.pair(channel, PairAttempt(key, id, group, pin, credentials, phoneName()))
    val paired =
      when (result) {
        is PairResult.Paired -> result
        is PairResult.Refused -> return PairOutcome.Problem(SyncProblems.words(result.reason, name ?: SyncWords.YOUR_PC, result.protocol))
        PairResult.WrongPc -> {
          unfinished.remove(pinned)
          return PairOutcome.Problem(SyncWords.WRONG_PC)
        }
        is PairResult.Failed -> return null
      }
    unfinished.remove(pinned)
    val pc = paired.members.listeners.firstOrNull { listener -> listener.pins.any { B64.decode(it)?.let { p -> PairCrypto.same(p, pin) } == true } } ?: paired.members.find(paired.members.admin)
    val peer = pc?.id ?: paired.members.admin
    identity.savePairing(credentials.device, credentials.key, paired.group, peer, paired.members, endpoint)
    data.turnOn(now())
    var stopped = false
    try {
      val before = changeSeqNow()
      val first = client.sync(channel, credentials, peer, paired.members.version)
      stopped = handle(first, pc ?: Member(peer, name ?: "", "pc", null, emptyList(), emptyList(), null, false), endpoint)
      // Nothing to ask about the settings: the ones this phone held back until that was known go now.
      if (!stopped && settledWithMoreToSend(SettingsChoice.CHECK, before)) stopped = syncPaired()
    } finally {
      // The app is told only after the status says paired, so it schedules its background syncs as a paired phone's.
      val state = withContext(NonCancellable) { refresh().state }
      if (stopped) onStopped() else if (state == PairState.PAIRED) onPaired()
    }
    return PairOutcome.Paired(pc?.name ?: name ?: SyncWords.YOUR_PC)
  }

  /**
   * What the failed connections and looks of one pairing or sync said, so a wrong PC or Local Network being off can be
   * told apart from a PC that just didn't answer.
   */
  private class Tries {
    var wrongPin = false
    var denied = false

    /** [block]'s result, or null for any failure but cancellation, noting a wrong pin ([countPin]) or Local Network off. */
    inline fun <T> attempt(countPin: Boolean = true, block: () -> T): T? =
      try {
        block()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (countPin && isPinFailure(e)) wrongPin = true
        if (isLocalNetworkDenied(e)) denied = true
        null
      }

    fun problem(): String = pairProblem(wrongPin, denied)
  }

  /** This phone's credentials, or null when there are none or the key can't be read right now ([KeyUnavailable]). */
  private fun credentialsNow(): Credentials? =
    try {
      identity.credentials()
    } catch (_: KeyUnavailable) {
      null
    }

  /** Stop syncing: tells the PC if it can be reached, then forgets the key and the member list. The data stays. */
  suspend fun stop() {
    lock.withLock {
      withContext(io) {
        val credentials = credentialsNow()
        val peer = identity.peer
        val member = peer?.let { identity.members?.find(it) }
        val endpoint = identity.lastGood
        if (credentials != null && member != null && endpoint != null) {
          val pins = member.pins.mapNotNull(B64::decode)
          attempt { connector.open(endpoint, pins) {}.use { client.leave(it, credentials, member.id, identity.members?.version ?: 0) } }
        }
        identity.forget()
        identity.resetCursors()
      }
      // Told after the status says unpaired, so the app schedules what an unpaired phone needs.
      refresh()
      onStopped()
    }
  }

  /** The newest change here that the last sync could have sent ([SyncData.localChangeSeq]). */
  @Volatile private var sentThrough = 0L

  private suspend fun changeSeqNow(): Long? =
    try {
      data.localChangeSeq()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }

  /**
   * Whether a change made here is newer than what the last sync could send. What a merge wrote never counts, so the
   * rows a sync merged in can't start sync after sync ([SyncOnChange]).
   */
  suspend fun changesUnsent(): Boolean = withContext(io) { changeSeqNow()?.let { it > sentThrough } ?: false }

  @Volatile private var quietUntil: TimeSource.Monotonic.ValueTimeMark? = null

  /** True while a sync runs and for 3 seconds after, so the changes it merged in don't start another sync. */
  fun quiet(): Boolean = _status.value.busy || quietUntil?.hasNotPassedNow() == true

  private fun busy(on: Boolean) {
    if (!on) quietUntil = TimeSource.Monotonic.markNow() + QUIET_MS.milliseconds
    _status.value = _status.value.copy(busy = on)
  }

  companion object {
    /** The words for a pairing that reached no PC: a wrong certificate, Local Network off on the iPhone, or no answer. */
    fun pairProblem(wrongPin: Boolean, localNetworkDenied: Boolean): String =
      when {
        wrongPin -> SyncWords.WRONG_PC
        localNetworkDenied -> SyncWords.LOCAL_NETWORK_OFF
        else -> SyncWords.UNREACHABLE
      }

    /** The whole hand-off ask, connecting included (docs/design/sync-design.md 3). */
    const val ASK_MS = 3_000L

    private const val QUIET_MS = 3_000L

    /** How many times one pairing asks the PC before it says it couldn't be reached. */
    private const val PAIR_ASKS = 2
  }
}
