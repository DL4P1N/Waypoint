package io.github.dl4p1n.waypoint.alarms

import io.github.dl4p1n.waypoint.core.Formats
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.Answer
import io.github.dl4p1n.waypoint.sync.engine.RingReminder
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** How the hand-off reaches the PC. The app's is SyncEngine; tests use a fake. */
interface HandOffLink {
  /** Whether the phone is paired. While it isn't, nothing else here is asked and reminders ring as they always have. */
  suspend fun paired(): Boolean

  /** The item's uid and whole record, sent with ring so the PC can show a reminder it hasn't synced yet. */
  suspend fun record(itemId: Long): Pair<String, SyncRecord>?

  /** Sends ring. The id of the PC that answered pc, or null to ring on the phone. */
  suspend fun ring(reminders: List<SyncMessages.Ringing>): String?

  /** Sends check to the PC that took the reminders. Null when it couldn't be asked. */
  suspend fun check(pc: String, reminders: List<RingReminder>): Answer.Checked?
}

/** What the phone shows. The app's is ReminderNotifier; tests keep a list. */
interface HandOffNotices {
  /** Rings as usual: the reminder's own notification, sound and all. */
  suspend fun ring(fired: List<FiredReminder>, now: LocalDateTime)

  /** The silent notice: the reminder is showing on the PC. */
  suspend fun quiet(fired: List<FiredReminder>, now: LocalDateTime)

  /** Takes the silent notices down: the reminders were answered on the PC or by sync. */
  suspend fun clear(itemIds: Collection<Long>)
}

/**
 * A reminder the PC took: enough to ring it here later, which PC has it, when it was handed over, and when to check
 * on it next. Times are the phone's wall-clock moments, as reminders keep them.
 */
@Serializable
data class Handed(
  val itemId: Long,
  val item: String,
  val at: String,
  val pc: String,
  val reminderId: Long,
  val remindAt: String,
  val message: String? = null,
  val followUp: Boolean = false,
  val cameBack: Boolean = false,
  val dueOn: String? = null,
  val since: String,
  val next: String,
)

/** Where the handed reminders are kept between alarms, so a check 5 minutes later still knows them. */
interface HandOffStore {
  fun load(): List<Handed>

  fun save(handed: List<Handed>)
}

/** The handed reminders in a small file of the phone's own, never backed up: they only mean something for minutes. */
class FileHandOffStore(private val file: File) : HandOffStore {
  private val serializer = ListSerializer(Handed.serializer())
  private val json = Json { ignoreUnknownKeys = true }

  @Synchronized
  override fun load(): List<Handed> = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())

  @Synchronized
  override fun save(handed: List<Handed>) {
    if (handed.isEmpty()) {
      file.delete()
      return
    }
    val partial = File(file.parentFile, file.name + ".partial")
    partial.writeText(json.encodeToString(serializer, handed))
    if (!partial.renameTo(file)) {
      file.delete()
      partial.renameTo(file)
    }
  }
}

class MemoryHandOffStore : HandOffStore {
  var handed: List<Handed> = emptyList()

  override fun load() = handed

  override fun save(handed: List<Handed>) {
    this.handed = handed
  }
}

/**
 * The reminder hand-off (docs/design/sync-design.md 3). When reminders come due on a paired phone, it asks the PC first: a
 * PC in use shows them, and the phone posts a silent notice and checks again every 5 minutes. Anything else rings
 * here as usual: an unpaired phone, no answer within 3 seconds, phone, a refusal, an error, a card closed on the PC
 * without an answer, or nobody at the PC. A reminder is never silenced without a PC that said it's in use and keeps
 * saying so, and one nobody answers there still rings here: after 15 minutes for a dose, after 2 hours for the rest. A
 * card can sit unseen behind a game or beside someone reading.
 *
 * A dose is only ever asked about for a day that still has something to answer. Once that day is marked taken, skipped
 * or finished on this phone, from To do or by a sync, its reminder isn't rung, handed over or checked on, and its
 * notice goes. A day that isn't settled is never dropped that way: tomorrow's, the one Not now is bringing back for a
 * night nobody answered, and one that only went past at midnight all still ring.
 */
class ReminderHandOff(
  private val link: HandOffLink,
  private val notices: HandOffNotices,
  private val store: HandOffStore,
  /** The item, or null once it's done, canceled or gone: then there's nothing left to ring. */
  private val openItem: suspend (Long) -> Item?,
  private val askMs: Long = ASK_MS,
  /**
   * Whether the day a dose's card is for is settled on this phone (DoseStore.cardSettled). False for anything that
   * isn't an open dose.
   */
  private val settled: suspend (itemId: Long, day: LocalDate) -> Boolean = { _, _ -> false },
) {
  private val lock = Mutex()

  /** The reminders that just came due: shown on the PC if it's in use, else rung here. */
  suspend fun deliver(due: List<FiredReminder>, now: LocalDateTime) {
    if (due.isEmpty()) return
    lock.withLock {
      // A dose whose day was answered since its reminder was set has nothing to ring about, here or on the PC.
      val fired = due.filterNot { isSettled(it.item.id, it.dueOn) }
      if (fired.isEmpty()) return
      var asked: List<Pair<FiredReminder, SyncMessages.Ringing>> = emptyList()
      try {
        if (!link.paired()) return notices.ring(fired, now)
        // The PC builds its card from the day the reminder is for and its follow-up mark, since its own copy of the
        // item may have moved on, and the record has neither.
        asked =
          fired.mapNotNull { f ->
            link.record(f.item.id)?.let { (uid, record) -> f to SyncMessages.Ringing(uid, wire(f.reminder.at), record, f.dueOn?.toString(), f.reminder.followUp) }
          }
        val pc = if (asked.isEmpty()) null else withTimeoutOrNull(askMs) { link.ring(asked.map { it.second }) }
        if (pc == null) return notices.ring(fired, now)
        val taken = asked.map { it.first }.toSet()
        // A reminder the phone couldn't describe to the PC rings here.
        fired.filter { it !in taken }.takeIf { it.isNotEmpty() }?.let { notices.ring(it, now) }
        notices.quiet(taken.toList(), now)
        val handed = asked.map { (f, r) -> handed(f, r.item, pc, now) }
        store.save(store.load().filter { old -> handed.none { it.itemId == old.itemId } } + handed)
      } catch (e: Exception) {
        // Never miss a reminder because of sync.
        notices.ring(fired, now)
        if (e is CancellationException) throw e
      }
    }
  }

  /** The 5-minute checks that are due: asks the PC what became of each card, and rings what it no longer shows. */
  suspend fun checkDue(now: LocalDateTime) {
    lock.withLock {
      val all = store.load()
      val due = all.filter { at(it.next) <= now }
      if (due.isEmpty()) return
      val keep = all.filter { it !in due }.toMutableList()
      try {
        val open = due.associateWith { openItem(it.itemId) }
        // Done or gone here already: the answer came by sync.
        open.filterValues { it == null }.keys.takeIf { it.isNotEmpty() }?.let { gone -> notices.clear(gone.map { it.itemId }) }
        // A dose whose day was answered here since, from To do or by a sync: there's nothing left to ask the PC about.
        val answeredHere = open.filterValues { it != null }.keys.filter { isSettled(it.itemId, dayOf(it)) }
        if (answeredHere.isNotEmpty()) notices.clear(answeredHere.map { it.itemId })
        for ((pc, entries) in open.filterValues { it != null }.keys.filter { it !in answeredHere }.groupBy { it.pc }) {
          val answer = runCatching { withTimeoutOrNull(askMs) { link.check(pc, entries.map { RingReminder(it.item, it.at) }) } }.getOrNull()
          if (answer == null || answer.each.size != entries.size) {
            ring(entries, open, now)
            continue
          }
          val answered = ArrayList<Handed>()
          val again = ArrayList<Handed>()
          for ((entry, word) in entries.zip(answer.each)) {
            when {
              word == "answered" -> answered += entry
              word == "showing" && answer.inUse -> {
                val next = now.plusMinutes(CHECK_MINUTES)
                val limit = if (open[entry]?.dose == true) DOSE_MINUTES else STOP_MINUTES
                // Unanswered for that long, it rings here once, like one the PC no longer shows.
                if (next.isAfter(at(entry.since).plusMinutes(limit))) again += entry else keep += entry.copy(next = wire(next))
              }
              else -> again += entry
            }
          }
          if (answered.isNotEmpty()) notices.clear(answered.map { it.itemId })
          if (again.isNotEmpty()) ring(again, open, now)
        }
      } catch (e: Exception) {
        ring(due, emptyMap(), now)
        if (e is CancellationException) throw e
      } finally {
        store.save(keep)
      }
    }
  }

  /** The reminder was answered on the phone: no more checks for it. */
  suspend fun forget(itemIds: Collection<Long>) {
    lock.withLock {
      val all = store.load()
      val left = all.filter { it.itemId !in itemIds }
      if (left.size != all.size) store.save(left)
    }
  }

  /**
   * After a sync, or a dose answered somewhere else on the phone: each dose card whose own day is settled goes, with
   * the checks on it. [showing] is the dose cards up on the phone by item, with the day each is for, the quiet notices
   * for those on the PC among them. Where one is up, it alone says whether the notice goes, since an older reminder
   * the PC took may be for another day of the same dose. Returns the items whose notices went.
   */
  suspend fun dropSettled(showing: Map<Long, LocalDate> = emptyMap()): Set<Long> =
    lock.withLock {
      val all = store.load()
      val handed = all.filter { isSettled(it.itemId, dayOf(it)) }
      if (handed.isNotEmpty()) store.save(all - handed.toSet())
      val gone = (handed.map { it.itemId }.filter { it !in showing } + showing.filter { (itemId, day) -> isSettled(itemId, day) }.keys).toSet()
      if (gone.isNotEmpty()) notices.clear(gone)
      gone
    }

  /** When the next check is due, for the alarm, or null when nothing is waiting on the PC. */
  fun nextCheckAt(): LocalDateTime? = store.load().minOfOrNull { at(it.next) }

  /** In doubt it isn't settled: a card too many is better than a dose nobody was asked about. */
  private suspend fun isSettled(itemId: Long, day: LocalDate?): Boolean =
    try {
      day != null && settled(itemId, day)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }

  private fun dayOf(entry: Handed): LocalDate? = entry.dueOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

  private suspend fun ring(entries: List<Handed>, open: Map<Handed, Item?>, now: LocalDateTime) {
    val fired = entries.mapNotNull { e -> (open[e] ?: openItem(e.itemId))?.let { fired(e, it) } }
    if (fired.isNotEmpty()) notices.ring(fired, now)
  }

  private fun handed(f: FiredReminder, uid: String, pc: String, now: LocalDateTime) =
    Handed(
      itemId = f.item.id,
      item = uid,
      at = wire(f.reminder.at),
      pc = pc,
      reminderId = f.reminder.id,
      remindAt = wire(f.reminder.at),
      message = f.reminder.message,
      followUp = f.reminder.followUp,
      cameBack = f.reminder.cameBack,
      dueOn = f.dueOn?.toString(),
      since = wire(now),
      next = wire(now.plusMinutes(CHECK_MINUTES)),
    )

  private fun fired(e: Handed, item: Item): FiredReminder =
    FiredReminder(item, StoredReminder(e.reminderId, e.itemId, at(e.remindAt), e.message, e.followUp, e.cameBack, null), dayOf(e))

  companion object {
    /** The whole ask, connecting included. */
    const val ASK_MS = 3_000L
    const val CHECK_MINUTES = 5L
    /** How long a reminder may show on the PC unanswered before it rings here too, and the same for a dose. */
    const val STOP_MINUTES = 120L
    const val DOSE_MINUTES = 15L

    /** A moment as ring and check carry it: local wall time, yyyy-MM-ddTHH:mm:ss. */
    fun wire(moment: LocalDateTime): String = Formats.storeMoment(moment)!!

    private fun at(text: String): LocalDateTime = Formats.readMoment(text)!!
  }
}
