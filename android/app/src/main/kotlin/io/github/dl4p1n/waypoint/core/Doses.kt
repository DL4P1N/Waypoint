package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** An answer on a dose's card. Took it keeps the time, Not now brings it back once, and Skip lets the day go. */
enum class DoseAnswer {
  Took,
  NotNow,
  Skip,
}

/** One time a dose was marked taken. [dueOn] is the day of the reminder it answered. */
data class DoseTaken(val dueOn: LocalDate, val takenAt: LocalDateTime)

/** A dose reminder and the times it was marked taken in the last month, newest first. */
data class DoseRecord(val item: Item, val taken: List<DoseTaken>)

/** What Took it came to. [recorded] is false when that day was already marked, so nothing was kept twice. */
data class DoseReply(val text: String, val recorded: Boolean)

/** "Did I take my meds?" read on the phone. [subject] is what was asked about, and [asksWhen] is "when did I last take it?". */
data class DoseQuestion(val subject: String, val asksWhen: Boolean)

/**
 * Doses are repeating reminders for taking medicine, ported from the PC's Doses. Only the times Took it was pressed
 * are kept, for a month, so "did I take it?" can be answered. Answers only say what was marked. They never suggest
 * taking one, and nothing counts missed days.
 */
object Doses {
  /** How long taken times are kept. */
  const val KEEP_DAYS = 30

  const val NONE_YET = "No reminders are marked as doses yet, so there are no times to go by."

  /** The row menu's words, the PC's. */
  const val MARK_AS_DOSE = "Mark as a dose"
  const val NOT_A_DOSE = "Not a dose"
  const val TOOK_IT = "Took it"
  const val ONLY_REPEATING = "Only a repeating reminder can be a dose."

  fun nowADose(title: String) = "$title is now a dose. Its reminder says $TOOK_IT."

  fun plainAgain(title: String) = "$title is a plain reminder again."

  /** Skip on a dose's card: nothing more this time, and it comes back next time. */
  fun skipped(title: String) = "Skipped: $title"

  fun movedOn(title: String) = "$title has already moved on to its next time."

  fun backOnce(minutes: Int, title: String) = "Back once in $minutes minutes: $title"

  private val generic =
    setOf("it", "them", "everything", "med", "meds", "medicine", "medicines", "medication", "medications", "pill", "pills", "dose", "doses", "tablet", "tablets")

  private val question =
    Regex(
      """^(?:(?<when>when)\s+(?:did|have)\s+i\s+(?:last\s+)?|(?:did|have|had)\s+i\s+(?:already\s+|actually\s+)?)(?:take|taken|took)\s+(?<what>.+?)(?:\s+last)?$""",
      RegexOption.IGNORE_CASE,
    )
  private val trailing = Regex("""\s+(?:today|yet|already|this morning|this afternoon|this evening|tonight)$""", RegexOption.IGNORE_CASE)
  private val leading = Regex("""^(?:all of my|all my|my|the|a|an)\s+""", RegexOption.IGNORE_CASE)

  private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.US)
  private val monthDay = DateTimeFormatter.ofPattern("MMM d", Locale.US)

  /** The question in [text], or null when it isn't one about taking something. */
  fun parseQuestion(text: String): DoseQuestion? {
    val trimmed = text.trim().trimEnd('?', '.', '!', ' ')
    val match = question.matchEntire(trimmed) ?: return null
    var subject = match.groups["what"]!!.value.trim()
    var before = ""
    while (before != subject) {
      before = subject
      subject = trailing.replace(subject, "").trim()
      subject = leading.replace(subject, "").trim()
    }
    return if (subject.isEmpty()) null else DoseQuestion(subject, match.groups["when"] != null)
  }

  /** Whether the question names no dose in particular, such as "my meds", so it's about all of them. */
  fun isGeneric(subject: String): Boolean = subject.trim().lowercase() in generic

  /** The doses a question is about: all of them for "my meds", otherwise the ones whose names match it best. */
  fun matching(doses: List<DoseRecord>, subject: String): List<DoseRecord> {
    if (isGeneric(subject)) return doses
    // Whole words, so "did I take out the trash?" can't match a "Workout supplement".
    val words = SearchWords.of(subject)
    val scored = doses.map { dose -> dose to words.count { word -> SearchWords.of(dose.item.title).any { it.equals(word, ignoreCase = true) } } }.filter { it.second > 0 }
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

  /** "Yes, at 8:12 AM today." or "Not marked today. Last marked yesterday at 8:05 AM." Only what was marked. */
  fun answer(dose: DoseRecord, asksWhen: Boolean, now: LocalDateTime): String {
    val today = now.toLocalDate()
    val latest = dose.taken.maxByOrNull { it.takenAt }
    val none = "Nothing marked in the last $KEEP_DAYS days."
    if (asksWhen) return if (latest == null) none else "Last marked ${whenOf(latest.takenAt, now)} at ${time(latest.takenAt)}."
    dose.taken.firstOrNull { it.dueOn == today }?.let { return "Yes, at ${time(it.takenAt)} ${whenOf(it.takenAt, now)}." }
    return if (latest == null) "Not marked today. $none" else "Not marked today. Last marked ${whenOf(latest.takenAt, now)} at ${time(latest.takenAt)}."
  }

  fun marked(title: String, at: LocalDateTime) = "$title: marked taken at ${time(at)}."

  /** "Already marked taken at 8:12 AM." Said instead of keeping the same day twice. */
  fun alreadyTaken(at: LocalDateTime, now: LocalDateTime): String {
    val day = whenOf(at, now)
    return if (day == "today") "Already marked taken at ${time(at)}." else "Already marked taken $day at ${time(at)}."
  }

  /** "today", "yesterday", "on Monday" within a week, or "on Nov 9". */
  fun whenOf(at: LocalDateTime, now: LocalDateTime): String =
    when (val days = ChronoUnit.DAYS.between(at.toLocalDate(), now.toLocalDate())) {
      0L -> "today"
      1L -> "yesterday"
      else -> if (days in 2..6) "on " + weekday.format(at) else "on " + monthDay.format(at)
    }

  fun time(at: LocalDateTime): String = Formats.time(at.toLocalTime())

  /** Whether an item is a dose that works as one: marked, and repeating on a schedule. */
  fun isDose(item: Item): Boolean = item.dose && item.recurrence != null

  /** Only a repeating item can be marked, and only a top one, as on the PC. */
  fun canMark(item: Item): Boolean = !item.done && item.recurrence != null && item.parentItemId == null

  /** How long after a dose's time a Took it with no day of its own can still be for that dose, once midnight has passed. */
  const val LATE_HOURS = 6L

  /**
   * Yesterday, when a Took it with no day of its own (from To do) is likely for last night's dose: the dose is on
   * today with today's time still ahead, and yesterday's time went by within the last [LATE_HOURS]. Midnight moves an
   * untaken dose on to today, so without this, Took it at 12:40 AM would use up tonight's and its reminder would never
   * come. The caller still checks that yesterday's went past untaken. Null otherwise.
   */
  fun lateDay(item: Item, now: LocalDateTime): LocalDate? {
    val time = item.dueTime ?: return null
    val today = now.toLocalDate()
    if (item.dueDate != today || !today.atTime(time).isAfter(now)) return null
    val missed = today.minusDays(1).atTime(time)
    return if (missed.isBefore(now) && missed.plusHours(LATE_HOURS).isAfter(now)) today.minusDays(1) else null
  }

  /** The oldest taken time still kept at [now]. */
  fun keptSince(now: LocalDateTime): LocalDateTime = now.minusDays(KEEP_DAYS.toLong())
}

/** The PC's SearchIndex.Words: words of three letters or more, a plural's s dropped, and the commonest words left out. */
object SearchWords {
  private const val MIN = 3
  private val ignored =
    setOf(
      "the", "and", "for", "that", "this", "with", "was", "are", "did", "what", "when", "where", "which", "who", "how",
      "about", "from", "have", "had", "has", "need", "needed", "write", "wrote", "find", "show", "look", "undo",
      "again", "back", "reopen", "not", "you", "your", "his", "her", "their", "can", "could", "should", "would", "want", "all",
    )

  fun of(text: String?): List<String> =
    (text ?: "")
      .split(Regex("""\s+"""))
      .filter { it.isNotEmpty() }
      .map { it.trim('.', ',', '!', '?', ':', ';', '"', '\'', '(', ')') }
      .filter { it.length >= MIN && it.lowercase() !in ignored }
      .map { if (it.length > MIN && it.endsWith('s')) it.dropLast(1) else it }
      .distinctBy { it.lowercase() }
}
