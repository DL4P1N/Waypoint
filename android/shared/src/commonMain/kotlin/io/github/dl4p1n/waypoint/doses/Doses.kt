package io.github.dl4p1n.waypoint.doses

import io.github.dl4p1n.waypoint.budget.SearchWords
import io.github.dl4p1n.waypoint.core.Recurrence
import io.github.dl4p1n.waypoint.core.time.daysTo
import io.github.dl4p1n.waypoint.core.time.isAfter
import io.github.dl4p1n.waypoint.core.time.isBefore
import io.github.dl4p1n.waypoint.core.time.minusDays
import io.github.dl4p1n.waypoint.core.time.plusDays
import io.github.dl4p1n.waypoint.core.time.plusHours
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.ReminderEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.dueAt
import io.github.dl4p1n.waypoint.data.dueOn
import io.github.dl4p1n.waypoint.data.usualOn
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime

/** An answer on a dose's card. Took it keeps the time, Not now brings it back once, and Skip lets the day go. */
enum class DoseAnswer {
  Took,
  NotNow,
  Skip,
}

/** One time a dose was marked taken. [dueOn] is the day of the reminder it answered. */
data class DoseTaken(val dueOn: LocalDate, val takenAt: LocalDateTime)

/** A dose reminder and the times it was marked taken in the last month, newest first. */
data class DoseRecord(val item: ItemEntity, val taken: List<DoseTaken>)

/** What Took it came to. [recorded] is false when that day was already marked, so nothing was kept twice. */
data class DoseReply(val text: String, val recorded: Boolean)

/** "Did I take my meds?" read on the phone. [subject] is what was asked about, and [asksWhen] is "when did I last take it?". */
data class DoseQuestion(val subject: String, val asksWhen: Boolean)

/**
 * Doses are repeating reminders for taking medicine, ported from the PC's Doses and shared by both phones. Only the
 * times Took it was pressed are kept, for a month, so "did I take it?" can be answered. Answers only say what was
 * marked. They never suggest taking one, and nothing counts missed days. [DoseStore] keeps them.
 */
object Doses {
  /** How long taken times are kept. */
  const val KEEP_DAYS = 30

  const val NONE_YET = "No reminders are marked as doses yet, so there are no times to go by."

  /** Said after a mark kept for another dose, when today's own has none. */
  const val TODAY_NOT_MARKED = "Today's isn't marked."

  /** The row menu's words, the PC's. */
  const val MARK_AS_DOSE = "Mark as a dose"
  const val NOT_A_DOSE = "Not a dose"
  const val TOOK_IT = "Took it"
  const val ONLY_REPEATING = "Only a repeating reminder can be a dose."

  /** The card's last button: nothing more this time. */
  const val SKIP = "Skip"

  fun nowADose(title: String) = "$title is now a dose. Its reminder says $TOOK_IT."

  fun plainAgain(title: String) = "$title is a plain reminder again."

  /** Skip on a dose's card: nothing more this time, and it comes back next time. */
  fun skipped(title: String) = "Skipped: $title"

  fun movedOn(title: String) = "$title has already moved on to its next time."

  fun backOnce(minutes: Int, title: String) = "Back once in $minutes minutes: $title"

  private val generic =
    setOf("it", "them", "everything", "med", "meds", "medicine", "medicines", "medication", "medications", "pill", "pills", "dose", "doses", "tablet", "tablets")

  // Group 1 is "when" for "when did I last take...", and group 2 what was asked about.
  private val question =
    Regex(
      """^(?:(when)\s+(?:did|have)\s+i\s+(?:last\s+)?|(?:did|have|had)\s+i\s+(?:already\s+|actually\s+)?)(?:take|taken|took)\s+(.+?)(?:\s+last)?$""",
      RegexOption.IGNORE_CASE,
    )
  private val trailing = Regex("""\s+(?:today|yet|already|this morning|this afternoon|this evening|tonight)$""", RegexOption.IGNORE_CASE)
  private val leading = Regex("""^(?:all of my|all my|my|the|a|an)\s+""", RegexOption.IGNORE_CASE)

  /** The question in [text], or null when it isn't one about taking something. */
  fun parseQuestion(text: String): DoseQuestion? {
    val trimmed = text.trim().trimEnd('?', '.', '!', ' ')
    val match = question.matchEntire(trimmed) ?: return null
    var subject = match.groups[2]!!.value.trim()
    var before = ""
    while (before != subject) {
      before = subject
      subject = trailing.replace(subject, "").trim()
      subject = leading.replace(subject, "").trim()
    }
    return if (subject.isEmpty()) null else DoseQuestion(subject, match.groups[1] != null)
  }

  /** Whether the question names no dose in particular, such as "my meds", so it's about all of them. */
  fun isGeneric(subject: String): Boolean = subject.trim().lowercase() in generic

  /** The doses a question is about: all of them for "my meds", otherwise the ones whose names match it best. */
  fun matching(doses: List<DoseRecord>, subject: String): List<DoseRecord> {
    if (isGeneric(subject)) return doses
    // Whole words, so "did I take out the trash?" can't match a "Workout supplement".
    val words = SearchWords.words(subject)
    val scored = doses.map { dose -> dose to words.count { word -> SearchWords.words(dose.item.title).any { it.equals(word, ignoreCase = true) } } }.filter { it.second > 0 }
    val best = scored.maxOfOrNull { it.second } ?: 0
    return scored.filter { it.second == best }.map { it.first }
  }

  /**
   * The answer to a did-I-take-it question, or null when [text] isn't one, or names something that isn't a dose
   * (such as "did I take out the trash?"), which is then read as anything else typed.
   */
  fun reply(text: String, doses: List<DoseRecord>, now: LocalDateTime): String? {
    val question = parseQuestion(text) ?: return null
    if (doses.isEmpty()) return if (isGeneric(question.subject)) NONE_YET else null
    val matching = matching(doses, question.subject)
    return when (matching.size) {
      0 -> null
      1 -> answer(matching[0], question.asksWhen, now)
      else -> matching.joinToString("\n") { "${it.item.title}: ${answer(it, question.asksWhen, now)}" }
    }
  }

  /**
   * "Yes, at 8:12 AM today." or "Not marked today. Last marked yesterday at 8:05 AM." Only what was marked.
   *
   * A mark is kept for the day of the dose it answered, which isn't always the day it was made: last night's dose can
   * be marked after midnight, one due just after midnight can be taken before it, and a card can be answered the next
   * day. So:
   * - Just after midnight ([askedNight]) the question is still about last night's dose, and a mark for it is a Yes.
   * - Late in the evening before a dose due just after midnight ([nightAhead]) a mark for that one is a Yes. Without
   *   one, a mark for today's isn't answered Yes, since the question may be about the one coming: "Marked at 12:35 AM
   *   today. Tomorrow's 12:30 AM dose isn't marked."
   * - A mark made on another day than its dose says which dose it was for: "Yes, at 12:20 AM today, for yesterday's dose."
   * - A mark made today is never answered with "Not marked today". When it was for an earlier dose and the question is
   *   about today's, it comes first: "Marked at 12:20 AM today, for yesterday's dose. Today's isn't marked."
   * - A dose that isn't due today ([dueToday]), such as one taken every other day or once a week, is never called not
   *   marked: "Not due today. Last marked yesterday at 9:10 AM. Next is due tomorrow at 9:00 AM."
   */
  fun answer(dose: DoseRecord, asksWhen: Boolean, now: LocalDateTime): String {
    val today = now.date
    val latest = dose.taken.maxByOrNull { it.takenAt }
    val none = "Nothing marked in the last $KEEP_DAYS days."
    if (asksWhen) return if (latest == null) none else "Last marked ${whenOf(latest.takenAt, now)} at ${time(latest.takenAt)}${forDose(latest, now)}."
    val doseTime = dose.item.dueAt
    val todays = dose.taken.firstOrNull { it.dueOn == today }
    nightAhead(doseTime, now)?.let { tomorrow ->
      dose.taken.firstOrNull { it.dueOn == tomorrow }?.let { return yes(it, now) }
      if (todays != null && nextDay(dose.item, today) == tomorrow) {
        return "Marked at ${time(todays.takenAt)} ${whenOf(todays.takenAt, now)}${forDose(todays, now)}. ${nextNotMarked(doseTime!!)}"
      }
    }
    val asked = todays ?: askedNight(doseTime, now)?.let { night -> dose.taken.firstOrNull { it.dueOn == night } }
    if (asked != null) return yes(asked, now)
    // One that isn't due today has nothing unmarked: it says so, and when the next one is.
    val next = if (dueToday(dose.item, today)) null else nextDue(dose.item, now)
    if (latest == null) return if (next == null) "Not marked today. $none" else "Not due today. $none $next"
    if (latest.takenAt.date == today) return "Marked at ${time(latest.takenAt)} today${forDose(latest, now)}. ${next ?: TODAY_NOT_MARKED}"
    val last = "Last marked ${whenOf(latest.takenAt, now)} at ${time(latest.takenAt)}${forDose(latest, now)}."
    return if (next == null) "Not marked today. $last" else "Not due today. $last $next"
  }

  /**
   * Whether the dose has one today: it's still waiting on today's or an earlier one, or today is one of its days and it
   * has already moved on (taken, skipped). Every other day and weekly doses have days with none.
   */
  fun dueToday(item: ItemEntity, today: LocalDate): Boolean {
    val due = item.dueOn ?: return true
    val recurrence = Recurrence.parse(item.recurrence) ?: return true
    return !due.isAfter(today) || recurrence.falls(due, today)
  }

  /** "Next is due tomorrow at 9:00 AM." or "Next is due on Dec 12." for a dose waiting on a later day. */
  private fun nextDue(item: ItemEntity, now: LocalDateTime): String? {
    val due = item.dueOn ?: return null
    val day = if (now.date.daysTo(due) == 1L) "tomorrow" else "on " + TodoWords.day(due).substringAfter(", ")
    return item.dueAt?.let { "Next is due $day at ${TodoWords.time(it)}." } ?: "Next is due $day."
  }

  private fun yes(taken: DoseTaken, now: LocalDateTime) = "Yes, at ${time(taken.takenAt)} ${whenOf(taken.takenAt, now)}${forDose(taken, now)}."

  /**
   * Yesterday, while a question asked just after midnight is still about last night's dose: its time of day ([dueAt])
   * went by less than [LATE_HOURS] ago and today's is still ahead. Someone asking at 12:30 AM about a 10 PM dose means
   * the one from two and a half hours ago, not tonight's. Null otherwise, and for a dose with no time of day.
   */
  fun askedNight(dueAt: LocalTime?, now: LocalDateTime): LocalDate? {
    val time = dueAt ?: return null
    val today = now.date
    if (!LocalDateTime(today, time).isAfter(now)) return null
    val yesterday = today.minusDays(1)
    return if (LocalDateTime(yesterday, time).plusHours(LATE_HOURS).isAfter(now)) yesterday else null
  }

  /**
   * Tomorrow, while a dose due just after midnight is less than [EARLY_HOURS] ahead: at 11:50 PM a 12:30 AM dose is the
   * one in 40 minutes, not the one from 23 hours ago. Null otherwise, and for a dose with no time of day. Whether
   * tomorrow has a dose at all is for the caller to check ([nextDay]).
   */
  fun nightAhead(dueAt: LocalTime?, now: LocalDateTime): LocalDate? {
    val time = dueAt ?: return null
    val tomorrow = now.date.plusDays(1)
    return if (now.plusHours(EARLY_HOURS).isAfter(LocalDateTime(tomorrow, time))) tomorrow else null
  }

  /**
   * The day of the dose's next one after [today]: its own day while that is still ahead, else the one that follows by
   * its schedule, counted from its usual date when it was moved for once.
   */
  fun nextDay(item: ItemEntity, today: LocalDate): LocalDate? {
    val due = item.dueOn ?: return null
    val recurrence = Recurrence.parse(item.recurrence) ?: return null
    return if (due.isAfter(today)) due else recurrence.next(item.usualOn ?: due, today)
  }

  /** ", for yesterday's dose" after the time of a mark made on another day than the dose it answered. Empty otherwise. */
  private fun forDose(taken: DoseTaken, now: LocalDateTime): String {
    if (taken.dueOn == taken.takenAt.date) return ""
    val day =
      when (val days = taken.dueOn.daysTo(now.date)) {
        -1L -> "tomorrow's"
        0L -> "today's"
        1L -> "yesterday's"
        in 2L..6L -> TodoWords.weekday(taken.dueOn) + "'s"
        else -> "the " + TodoWords.day(taken.dueOn).substringAfter(", ")
      }
    return ", for $day dose"
  }

  /**
   * "Vitamin D: marked taken at 8:12 AM." When it's kept for another day's dose ([dueOn]) than the day it's pressed
   * on, it says which: "..., for tomorrow's dose." or "..., for yesterday's dose."
   */
  fun marked(title: String, at: LocalDateTime, dueOn: LocalDate? = null) =
    "$title: marked taken at ${time(at)}${dueOn?.let { forDose(DoseTaken(it, at), at) }.orEmpty()}."

  /**
   * A card for today's dose answered late in the evening, with one due just after midnight still open: which was
   * marked, and that the one coming isn't.
   */
  fun markedBeforeNext(title: String, at: LocalDateTime, dueAt: LocalTime) = "$title: marked taken at ${time(at)}, for today's dose. ${nextNotMarked(dueAt)}"

  /** "Tomorrow's 12:30 AM dose isn't marked." */
  fun nextNotMarked(dueAt: LocalTime) = "Tomorrow's ${TodoWords.time(dueAt)} dose isn't marked."

  /**
   * "Already marked taken at 8:12 AM." Said instead of keeping the same day twice. A mark made on another day than its
   * dose says which dose it was for: "Already marked taken at 11:50 PM, for tomorrow's dose."
   */
  fun alreadyTaken(taken: DoseTaken, now: LocalDateTime): String {
    val day = whenOf(taken.takenAt, now)
    return "Already marked taken ${if (day == "today") "" else "$day "}at ${time(taken.takenAt)}${forDose(taken, now)}."
  }

  /** "today", "yesterday", "on Monday" within a week, or "on Nov 9". */
  fun whenOf(at: LocalDateTime, now: LocalDateTime): String =
    when (val days = at.date.daysTo(now.date)) {
      0L -> "today"
      1L -> "yesterday"
      else -> "on " + if (days in 2..6) TodoWords.weekday(at.date) else TodoWords.day(at.date).substringAfter(", ")
    }

  fun time(at: LocalDateTime): String = TodoWords.time(at.time)

  /** Whether something is a dose that works as one: marked, and repeating on a schedule. */
  fun isDose(dose: Boolean, recurring: Boolean): Boolean = dose && recurring

  fun isDose(item: ItemEntity): Boolean = isDose(item.dose, !item.recurrence.isNullOrBlank())

  /** Only a repeating item can be marked, and only a top one, as on the PC. */
  fun canMark(done: Boolean, recurring: Boolean, isStep: Boolean): Boolean = !done && recurring && !isStep

  fun canMark(item: ItemEntity): Boolean = canMark(item.done, !item.recurrence.isNullOrBlank(), item.parentItemId != null)

  /** How long after a dose's time a Took it with no day of its own can still be for that dose, once midnight has passed. */
  const val LATE_HOURS = 6L

  /** How long before a dose due tomorrow a Took it with no day of its own already counts for it. The same as [LATE_HOURS]. */
  const val EARLY_HOURS = LATE_HOURS

  /**
   * Yesterday, when a Took it with no day of its own (from To do) is likely for last night's dose: the dose is on
   * today ([dueOn]) with today's time ([dueAt]) still ahead, and yesterday's time went by within the last
   * [LATE_HOURS]. Midnight moves an untaken dose on to today, so without this, Took it at 12:40 AM would use up
   * tonight's and its reminder would never come. The caller still looks at yesterday's: one that went past untaken is
   * taken now, and one already marked stays as it is ([DoseStore.take]). Null otherwise.
   */
  fun lateDay(dueOn: LocalDate?, dueAt: LocalTime?, now: LocalDateTime): LocalDate? = if (dueOn == now.date) askedNight(dueAt, now) else null

  fun lateDay(item: ItemEntity, now: LocalDateTime): LocalDate? = lateDay(item.dueOn, item.dueAt, now)

  /**
   * Tomorrow, when a Took it with no day of its own is for tomorrow's dose taken early: the dose's next one
   * ([nextDay]) is tomorrow, less than [EARLY_HOURS] ahead. A 12:30 AM dose taken at 11:50 PM is the one coming, so its
   * reminder doesn't follow 40 minutes later, and it isn't turned down because today's was marked 23 hours ago. Null
   * otherwise. The PC's EarlyDay, and tests/vectors/dose-marks.json holds both to it.
   */
  fun earlyDay(item: ItemEntity, now: LocalDateTime): LocalDate? = nightAhead(item.dueAt, now)?.takeIf { nextDay(item, now.date) == it }

  /**
   * The day a dose's reminder is for when it carries none of its own, the PC's Doses.CardDay: the dose's day, except
   * for the one Not now brings back ([followUp]) when it goes off before the dose's time. Less than [EARLY_HOURS]
   * before, it's still for that dose: it came from a reminder set ahead of it, such as an hour before, and a Took it
   * then would count for it anyway. Any earlier, the dose has moved on since Not now was pressed, so it's for the dose
   * whose time had last come by then: Not now at 11:53 PM comes back at 12:03 AM for the night it was set, and one
   * pressed at 10 PM on a phone whose day another device's midnight had already ended comes back at 10:10 PM for that
   * same day. Null with no day.
   */
  fun cardDay(dueOn: LocalDate?, dueAt: LocalTime?, followUp: Boolean, at: LocalDateTime): LocalDate? {
    val day = dueOn ?: return null
    val time = dueAt ?: return day
    val due = LocalDateTime(day, time)
    if (!followUp || !at.isBefore(due) || at.plusHours(EARLY_HOURS).isAfter(due)) return day
    return if (at.time < time) at.date.minusDays(1) else at.date
  }

  /**
   * Whether Not now on a card for [day] still brings it back once the dose has moved on from that day: the day isn't
   * over here, or its time went by less than [LATE_HOURS] ago, as long as a Took it with no day of its own would still
   * count for it. Not now on last night's 10 PM card at 12:05 AM comes back at 12:15 AM; the next afternoon it
   * doesn't. The PC's Doses.ComesBack.
   */
  fun comesBack(day: LocalDate, dueAt: LocalTime?, now: LocalDateTime): Boolean =
    !day.isBefore(now.date) || (dueAt != null && LocalDateTime(day, dueAt).plusHours(LATE_HOURS).isAfter(now))

  /**
   * [cardDay] for one of the dose's reminder rows: the day this phone kept on it when it has one (a sync, which doesn't
   * carry it, leaves it empty), else the PC's rule.
   */
  fun cardDay(item: ItemEntity, reminder: ReminderEntity): LocalDate? {
    StoredForms.readDate(reminder.dueOn)?.let { return it }
    val at = StoredForms.readMoment(reminder.remindAt) ?: return item.dueOn
    return cardDay(item.dueOn, item.dueAt, reminder.followUp, at)
  }

  /** The oldest taken time still kept at [now]. */
  fun keptSince(now: LocalDateTime): LocalDateTime = LocalDateTime(now.date.minusDays(KEEP_DAYS.toLong()), now.time)
}
