package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncPlace
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.PairCrypto
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Instant
import kotlinx.serialization.json.JsonObject

/** How a session ended. */
sealed interface SessionResult {
  /**
   * Both sides' changes went across. [clockApartMinutes] is set when the clocks are more than 2 minutes apart, for
   * the clock note. [members] is a newer member list, when the listener sent one.
   */
  data class Synced(val pushed: Int, val pulled: Int, val clockApartMinutes: Long?, val members: Members?, val presence: Presence?) : SessionResult

  /** The listener said no: unknown, removed, clocks or update. [protocol] is the listener's, for update. */
  data class Refused(val reason: String, val protocol: Int?) : SessionResult

  /** The connection broke or the listener answered something that doesn't follow the protocol. Nothing was merged. */
  data class Failed(val why: String) : SessionResult
}

/** What pairing needs: the code's key and id, the group it names (empty for a typed code), and the pinned certificate. */
class PairAttempt(
  val key: ByteArray,
  val id: ByteArray,
  val group: ByteArray,
  val fingerprint: ByteArray,
  val credentials: Credentials,
  val name: String,
)

sealed interface PairResult {
  data class Paired(val group: String, val members: Members) : PairResult

  /** proof, used or expired, or update. */
  data class Refused(val reason: String, val protocol: Int?) : PairResult

  /** The answer didn't prove the listener saw this code: it isn't the PC that made it. */
  data object WrongPc : PairResult

  data class Failed(val why: String) : PairResult
}

/**
 * The phone's side of a session (docs/design/sync-design.md 2.3 to 2.6): log in, send this phone's changes in pages, take
 * the listener's in pages, and merge them all in one write once the last page is in. A session that breaks before
 * the end merges nothing, and the next one starts again from the same cursors.
 */
class SyncClient(
  private val store: SyncStore,
  private val now: () -> Instant,
  private val app: String,
  private val pageRecords: Int = 500,
  private val pageBytes: Int = 1024 * 1024,
  /** Hears of records skipped because they can't be read, without their values. */
  private val log: (String) -> Unit = {},
) {
  /** Pairs with the listener that made the code, on [channel]. The channel stays open for the first sync. */
  suspend fun pair(channel: MessageChannel, attempt: PairAttempt): PairResult {
    val verifier = PairCrypto.verifier(attempt.credentials.key)
    val device = attempt.credentials.device
    val proof = PairCrypto.phoneProof(attempt.key, attempt.id, attempt.group, attempt.fingerprint, device, verifier)
    return try {
      channel.send(SyncMessages.pair(device, attempt.name, verifier, attempt.id, proof))
      val reply = channel.receive() ?: return PairResult.Failed("closed")
      when (val answer = SyncMessages.read(reply)) {
        is Answer.Refused -> PairResult.Refused(answer.reason, answer.protocol)
        is Answer.Paired -> {
          val expected = PairCrypto.pcAnswer(attempt.key, attempt.id, attempt.group, attempt.fingerprint, device, verifier)
          val got = B64.decode(answer.answer, 32)
          when {
            got == null || !PairCrypto.same(expected, got) -> PairResult.WrongPc
            // A QR names its group, and the answer must be for that group. A typed code learns it here.
            attempt.group.isNotEmpty() && B64.decode(answer.group)?.let { PairCrypto.same(it, attempt.group) } != true -> PairResult.WrongPc
            B64.decode(answer.group, 16) == null -> PairResult.Failed("bad group")
            answer.members.find(device)?.removed != false -> PairResult.Failed("not in the member list")
            else -> PairResult.Paired(answer.group, answer.members)
          }
        }
        else -> PairResult.Failed("unexpected answer")
      }
    } catch (e: ConnectionError) {
      PairResult.Failed(e.message ?: "connection")
    } catch (e: ProtocolError) {
      PairResult.Failed(e.message ?: "protocol")
    }
  }

  /**
   * One whole sync with the listener [peer] (its device id). Sends bye and leaves the channel for the caller to
   * close.
   */
  suspend fun sync(channel: MessageChannel, credentials: Credentials, peer: String, membersVersion: Int): SessionResult {
    var staged = false
    try {
      val epoch = store.epoch()
      val started = now().toEpochMilliseconds()
      channel.send(SyncMessages.hello(credentials.device, credentials.key, epoch, started, store.cursorFor(peer), membersVersion, app))
      val welcome =
        when (val answer = SyncMessages.read(channel.receive() ?: return SessionResult.Failed("closed"))) {
          is Answer.Refused -> return SessionResult.Refused(answer.reason, answer.protocol)
          is Answer.Welcome -> answer
          else -> return SessionResult.Failed("unexpected answer")
        }
      if (welcome.device != peer) return SessionResult.Failed("another device answered")
      if (welcome.protocol != SyncMessages.PROTOCOL) return SessionResult.Refused("update", welcome.protocol)
      val apart = abs(welcome.clock - started)
      if (apart > DAY_MS) return SessionResult.Refused("clocks", welcome.protocol)
      val clockNote = if (apart > CLOCK_NOTE_MS) (apart / 60_000.0).roundToLong() else null

      // A listener with a new epoch put a backup in place, which may be from before changes it sent here. It reads this
      // phone's feed from the start, and those go with it, so the newest of each thing wins there too. With no cursor
      // (this phone paired again, or restored a backup) it can't tell whether the listener has since, so they go too.
      if (store.cursorFor(peer)?.epoch != welcome.epoch) store.offerAgain(peer)

      // This phone's changes, from where the listener says it is.
      var pushed = 0
      var since = welcome.yours
      // Where the last page ended inside a change number with more records than a page takes. The listener merges
      // nothing until the last page, so only that page's change number becomes its cursor.
      var after: SyncPlace? = null
      while (true) {
        val page = store.readFeed(peer, since, pageRecords, pageBytes, after)
        val from = if (page.reset) 0L else since.seq
        if (page.records.isEmpty() && !page.more && page.through == from && !page.reset) break
        channel.send(SyncMessages.push(page.records, page.through, page.more))
        val took =
          when (val answer = SyncMessages.read(channel.receive() ?: return SessionResult.Failed("closed"))) {
            is Answer.Took -> answer
            // The listener's merge said no: clocks, when a record is stamped more than a day ahead of it.
            is Answer.Refused -> return SessionResult.Refused(answer.reason, answer.protocol ?: welcome.protocol)
            else -> return SessionResult.Failed("unexpected answer")
          }
        if (took.through != page.through) return SessionResult.Failed("the listener took another page")
        pushed += page.records.size
        since = SyncCursor(epoch, page.through)
        after = page.after
        if (!page.more) break
      }

      // The listener's changes, staged until the last page is in, then merged in one write.
      // A cursor from an old epoch is sent as it is: the listener answers with reset and its feed from the start.
      // Pages kept from a session that broke off partway are still staged: this one goes on from where they end.
      val from = store.cursorFor(peer)
      val resumed = store.stagedThrough(peer, from, welcome.epoch)
      staged = resumed != null
      var cursor = resumed ?: from ?: SyncCursor(welcome.epoch, 0)
      var pulled = 0
      while (true) {
        try {
          channel.send(SyncMessages.pull(cursor, pageRecords))
        } catch (e: ConnectionError) {
          return cutOff(peer, staged, from, cursor, e.message ?: "connection")
        }
        val answer =
          try {
            channel.receive()
          } catch (e: ConnectionError) {
            return cutOff(peer, staged, from, cursor, e.message ?: "connection")
          } ?: return cutOff(peer, staged, from, cursor, "closed")
        val changes = SyncMessages.read(answer) as? Answer.Changes ?: return failed(peer, staged, "unexpected answer")
        if (changes.reset) {
          store.dropStaged(peer)
          pulled = 0
        }
        if (changes.unreadable > 0) log("Sync skipped ${changes.unreadable} record(s) from the PC that can't be read.")
        store.stage(peer, changes.records)
        staged = true
        pulled += changes.records.size
        cursor = SyncCursor(welcome.epoch, changes.through)
        if (!changes.more) break
      }
      if (pulled > 0 || cursor != store.cursorFor(peer)) {
        val merged = store.mergeStaged(peer, cursor, now())
        staged = false
        merged.refused?.let { return SessionResult.Refused(it, welcome.protocol) }
      } else {
        store.dropStaged(peer)
        staged = false
      }
      runCatching { channel.send(SyncMessages.bye()) }
      return SessionResult.Synced(pushed, pulled, clockNote, welcome.members, welcome.presence)
    } catch (e: ConnectionError) {
      return failed(peer, staged, e.message ?: "connection")
    } catch (e: ProtocolError) {
      return failed(peer, staged, e.message ?: "protocol")
    }
  }

  /** Tells the listener this phone is leaving the group (Stop syncing), after logging in. */
  suspend fun leave(channel: MessageChannel, credentials: Credentials, peer: String, membersVersion: Int): Boolean =
    try {
      channel.send(SyncMessages.hello(credentials.device, credentials.key, store.epoch(), now().toEpochMilliseconds(), store.cursorFor(peer), membersVersion, app))
      val welcome = channel.receive()?.let(SyncMessages::read)
      if (welcome is Answer.Welcome && welcome.device == peer) {
        channel.send(SyncMessages.leave())
        val ok = channel.receive()?.let(SyncMessages::read) == Answer.Ok
        runCatching { channel.send(SyncMessages.bye()) }
        ok
      } else false
    } catch (_: ConnectionError) {
      false
    } catch (_: ProtocolError) {
      false
    }

  /**
   * One question in a short session of its own, for the reminder hand-off (docs/design/sync-design.md 3): log in, send
   * [question] (ring or check), read the answer, say bye. Nothing is pushed or pulled. Returns the answer, a refusal,
   * or null when the listener closed or another device answered. Throws on a broken connection or a bad answer.
   */
  suspend fun ask(channel: MessageChannel, credentials: Credentials, peer: String, membersVersion: Int, question: JsonObject): Answer? {
    channel.send(SyncMessages.hello(credentials.device, credentials.key, store.epoch(), now().toEpochMilliseconds(), store.cursorFor(peer), membersVersion, app))
    when (val welcome = SyncMessages.read(channel.receive() ?: return null)) {
      is Answer.Refused -> return welcome
      is Answer.Welcome -> if (welcome.device != peer || welcome.protocol != SyncMessages.PROTOCOL) return null
      else -> return null
    }
    channel.send(question)
    val answer = SyncMessages.read(channel.receive() ?: return null)
    runCatching { channel.send(SyncMessages.bye()) }
    return answer
  }

  /** The connection broke while the listener's feed was coming in: what's staged is kept for the next session. */
  private suspend fun cutOff(peer: String, staged: Boolean, from: SyncCursor?, through: SyncCursor, why: String): SessionResult.Failed {
    if (staged) store.keepStaged(peer, from, through)
    return SessionResult.Failed(why)
  }

  private suspend fun failed(peer: String, staged: Boolean, why: String): SessionResult.Failed {
    if (staged) store.dropStaged(peer)
    return SessionResult.Failed(why)
  }

  companion object {
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val CLOCK_NOTE_MS = 2L * 60 * 1000
  }
}
