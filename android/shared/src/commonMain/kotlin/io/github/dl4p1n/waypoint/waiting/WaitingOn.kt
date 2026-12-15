package io.github.dl4p1n.waypoint.waiting

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.extras.WaitingOnEntity
import io.github.dl4p1n.waypoint.data.extras.WaitingRow
import io.github.dl4p1n.waypoint.data.itemKind
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.todo.TodoWords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus

/**
 * An item that's waiting on someone else, such as a reply from a professor. It stays quiet until its follow-up day.
 * The PC also notices their reply in email; the phones read no email, so [repliedAt] only ever comes from the PC.
 * The shared (kotlinx-datetime) form of the Android app's core.Waiting.
 */
data class Waiting(
  val itemId: Long,
  val title: String,
  val who: String,
  val topic: String?,
  val since: LocalDateTime,
  val followUpOn: LocalDate,
  val email: String? = null,
  val repliedAt: LocalDateTime? = null,
  val replyFrom: String? = null,
  val replySubject: String? = null,
) {
  /** Its follow-up day came, or they wrote back, so it's worth seeing again. */
  fun isDue(today: LocalDate): Boolean = repliedAt != null || followUpOn <= today
}

/** The short replies to a follow-up nudge, which work with no sorter, as on the PC. */
enum class WaitingWord {
  StillWaiting,
  Draft,
}

/** A stored wait as the rules read it, with its item's [title]. */
fun WaitingOnEntity.toWaiting(title: String) =
  Waiting(
    itemId = itemId,
    title = title,
    who = who,
    topic = topic,
    since = StoredForms.readMoment(since)!!,
    followUpOn = StoredForms.readDate(followUpOn)!!,
    email = email,
    repliedAt = StoredForms.readMoment(repliedAt),
    replyFrom = replyFrom,
    replySubject = replySubject,
  )

fun WaitingRow.toWaiting() = wait.toWaiting(title)

/**
 * The fixed rules for waiting items, ported from the PC's WaitingOn: when to check back, what the nudge says, and the
 * draft. The Android app's core.WaitingOn on kotlinx-datetime, rule for rule and word for word (WaitingOnTest).
 */
object WaitingOn {
  const val DEFAULT_FOLLOW_UP_DAYS = 3

  /** The one nudge comes mid-morning, when an email is easy to send. */
  val NUDGE_TIME: LocalTime = LocalTime(10, 0)

  /** The PC's words for the row menu and the form. */
  const val WAITING_ON_SOMEONE = "Waiting on someone..."
  const val COPY_DRAFT = "Copy follow-up draft"
  const val STILL_WAITING = "Still waiting"
  const val NOT_WAITING = "Not waiting anymore"
  const val A_FEW_MORE_DAYS = "A few more days"
  const val NEXT_WEEK = "Next week"
  const val PICK_A_DATE = "Pick a date..."
  const val WAIT_UNTIL_THEN = "Wait until then"
  const val FOLLOW_UP = "Follow up"
  const val FORM_TITLE = "Waiting on"
  const val FILTER = "Waiting on"
  const val WHO = "Who"
  const val ABOUT = "About, optional"
  const val CHECK_BACK = "Check back"

  /** The PC says its email is for noticing a reply. The phones read no email, so here it only addresses the draft. */
  const val EMAIL = "Their email, optional, for the follow-up draft"
  const val SAY_WHO = "Say who you're waiting on."
  const val BAD_EMAIL = "That email doesn't look right. Leave it empty if you're not sure."
  const val ONLY_OPEN = "Only your own open items can wait on someone."
  const val NOBODY = "You're not waiting on anyone right now."

  private val stillWords = setOf("still waiting", "still waiting on it", "still waiting on them", "no reply yet", "nothing yet")
  private val draftWords = setOf("draft follow up", "draft a follow up", "follow up draft", "draft the follow up", "write a follow up", "draft it")
  private val wordPattern = Regex("""[\p{L}\p{N}']+""")

  /** A few days on, moved to Monday when that lands on a weekend, since that's when people answer. */
  fun defaultFollowUp(from: LocalDate): LocalDate {
    val day = from.plus(DEFAULT_FOLLOW_UP_DAYS, DateTimeUnit.DAY)
    return when (day.dayOfWeek) {
      DayOfWeek.SATURDAY -> day.plus(2, DateTimeUnit.DAY)
      DayOfWeek.SUNDAY -> day.plus(1, DateTimeUnit.DAY)
      else -> day
    }
  }

  /** A date the user gave, unless it's already gone by, in which case the usual few days. */
  fun followUpOr(asked: LocalDate?, today: LocalDate): LocalDate = if (asked != null && asked > today) asked else defaultFollowUp(today)

  fun titleFor(who: String, topic: String?): String =
    if (topic.isNullOrBlank()) "Hear back from ${who.trim()}" else "Hear back from ${who.trim()} about ${topic.trim()}"

  /** What the wait is about, from a title like "Hear back from Prof. Quill about the extension". */
  fun topicOf(title: String): String? {
    val at = title.lastIndexOf(" about ", ignoreCase = true)
    val topic = if (at >= 0) title.substring(at + " about ".length).trim().trimEnd('.') else null
    return topic?.takeIf { it.isNotBlank() }
  }

  fun nudgeMessage(waiting: Waiting): String =
    "Follow up with ${waiting.who}? Say \"still waiting\" to check again in a few days, or \"draft follow up\" for a short note."

  /** What Follow up answers with: the note to copy, and nothing sent. */
  fun draftReply(waiting: Waiting): String = "Here's a follow-up for ${waiting.who} to copy into an email:\n\n${draft(waiting)}"

  fun replyMessage(who: String, subject: String?): String =
    if (subject.isNullOrBlank()) "$who wrote back. Mark this done if that settles it."
    else "$who wrote back: \"${subject.trim()}\". Mark this done if that settles it."

  /** A short, polite follow-up to copy into an email. It's only ever text: nothing here sends anything. */
  fun draft(waiting: Waiting): String {
    val topic = waiting.topic ?: topicOf(waiting.title)
    val about = topic?.let { " about ${lowerFirst(it)}" } ?: ""
    val whenText = TodoWords.topDate(waiting.since.date)
    return "${greeting(waiting.who)}\n\nI wanted to follow up on my message from $whenText$about. When you have a moment, could you let me know where things stand?\n\nThank you,"
  }

  /** The subject the PC gives the email it opens: "Following up: the extension". */
  fun subject(waiting: Waiting): String = "Following up: ${waiting.topic ?: waiting.title}"

  /** "Hi Prof. Quill," for a name, and "Hello," for an office like HR or something vague like "my professor". */
  fun greeting(who: String): String {
    val name = who.trim()
    val letters = name.filter { it.isLetter() }
    val isName = letters.isNotEmpty() && name[0].isUpperCase() && !(letters.all { it.isUpperCase() } && letters.length <= 4)
    return if (isName) "Hi $name," else "Hello,"
  }

  fun parseWord(text: String): WaitingWord? {
    val clean = words(text.replace("-", " ")).joinToString(" ") { it.lowercase() }
    return when (clean) {
      in stillWords -> WaitingWord.StillWaiting
      in draftWords -> WaitingWord.Draft
      else -> null
    }
  }

  /** "today", "tomorrow", or the day's name, to sit in the middle of a sentence. */
  fun whenOf(day: LocalDate, today: LocalDate): String {
    val days = today.daysUntil(day)
    return when {
      days <= 0 -> "today"
      days == 1 -> "tomorrow"
      else -> TodoRows.dayLabel(day, today)
    }
  }

  /** What Mark waiting says, the PC's words. */
  fun marked(who: String, title: String, day: LocalDate, today: LocalDate) = "Waiting on $who: $title. I'll check in ${whenOf(day, today)}."

  fun stillWaiting(who: String, day: LocalDate, today: LocalDate) = "Still waiting on $who. I'll check in ${whenOf(day, today)}."

  fun stopped(who: String) = "Not waiting on $who anymore"

  fun copied(who: String) = "Copied a follow-up for $who. Nothing was sent."

  /** What a row says about its wait, such as "Waiting on Prof. Quill until Thu, Nov 12". */
  fun detail(waiting: Waiting?): String? =
    when {
      waiting == null -> null
      waiting.repliedAt != null -> "${waiting.who} wrote back"
      else -> "Waiting on ${waiting.who} until ${TodoWords.day(waiting.followUpOn)}"
    }

  /** "Waiting on  ·  2", or the name alone when nothing's waiting. */
  fun filterLabel(count: Int): String = if (count > 0) "$FILTER  ·  $count" else FILTER

  /** The choices the form offers for Check back, the usual few days first. */
  fun choices(today: LocalDate): List<Pair<String, LocalDate>> {
    val usual = defaultFollowUp(today)
    val week = today.plus(7, DateTimeUnit.DAY)
    val twoWeeks = today.plus(14, DateTimeUnit.DAY)
    return listOf(
      "In a few days, ${TodoWords.day(usual)}" to usual,
      "Tomorrow" to today.plus(1, DateTimeUnit.DAY),
      "Next week, ${TodoWords.day(week)}" to week,
      "In two weeks, ${TodoWords.day(twoWeeks)}" to twoWeeks,
    )
  }

  /** Why the form can't be saved yet, or null. */
  fun problem(who: String, email: String?): String? =
    when {
      who.isBlank() -> SAY_WHO
      !email.isNullOrBlank() && '@' !in email -> BAD_EMAIL
      else -> null
    }

  /** Whether the menu offers "Waiting on someone...": an open top task or deadline that isn't waiting yet. */
  fun canWait(item: ItemEntity): Boolean = canWait(item.itemKind, item.done, item.canceled, item.parentItemId != null)

  /** [canWait] for an item read some other way, such as the Android app's own Item. */
  fun canWait(kind: ItemKind?, done: Boolean, canceled: Boolean, isStep: Boolean): Boolean =
    !done && !canceled && !isStep && (kind == ItemKind.Task || kind == ItemKind.Deadline)

  /** The nudge's moment. */
  fun nudgeAt(day: LocalDate): LocalDateTime = LocalDateTime(day, NUDGE_TIME)

  private fun words(text: String): List<String> = wordPattern.findAll(text).map { it.value }.toList()

  private fun lowerFirst(text: String): String =
    if (text.length > 1 && text[0].isUpperCase() && text[1].isLowerCase()) text[0].lowercaseChar() + text.substring(1) else text
}
