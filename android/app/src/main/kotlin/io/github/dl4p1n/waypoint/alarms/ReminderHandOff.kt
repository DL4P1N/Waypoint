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
 */
class ReminderHandOff(
  private val link: HandOffLink,
  private val notices: HandOffNotices,
  private val store: HandOffStore,
  /** The item, or null once it's done, canceled or gone: then there's nothing left to ring. */
  private val openItem: suspend (Long) -> Item?,
  private val askMs: Long = ASK_MS,
) {
  private val lock = Mutex()

  /** The reminders that just came due: shown on the PC if it's in use, else rung here. */
  suspend fun deliver(fired: List<FiredReminder>, now: LocalDateTime) {
    if (fired.isEmpty()) return
    lock.withLock {
      var asked: List<Pair<FiredReminder, SyncMessages.Ringing>> = emptyList()
      try {
        if (!link.paired()) return notices.ring(fired, now)
        asked = fired.mapNotNull { f -> link.record(f.item.id)?.let { (uid, record) -> f to SyncMessages.Ringing(uid, wire(f.reminder.at), record) } }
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
        for ((pc, entries) in open.filterValues { it != null }.keys.groupBy { it.pc }) {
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

  /** When the next check is due, for the alarm, or null when nothing is waiting on the PC. */
  fun nextCheckAt(): LocalDateTime? = store.load().minOfOrNull { at(it.next) }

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

  private fun fired(e: Handed, item: Item): FiredReminder {
    val dueOn = e.dueOn?.let(java.time.LocalDate::parse)
    return FiredReminder(item, StoredReminder(e.reminderId, e.itemId, at(e.remindAt), e.message, e.followUp, e.cameBack, null), dueOn)
  }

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
