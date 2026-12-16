package io.github.dl4p1n.waypoint.waiting

import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.data.ItemEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.plus

/** Waiting on, the PC's rules and words, as the Android app's ExtrasRulesTest pins them. All the data is made up. */
class WaitingOnTest {
  private val today = LocalDate(2026, 12, 9)
  private val wait =
    Waiting(7, "Ask about the made up extension", "Prof. Ash", "the made up extension", LocalDateTime(2026, 12, 7, 10, 5), LocalDate(2026, 12, 11), "ash@example.edu")

  @Test
  fun the_usual_check_back_is_a_few_days_and_never_a_weekend() {
    assertEquals(LocalDate(2026, 12, 14), WaitingOn.defaultFollowUp(LocalDate(2026, 12, 10)))
    assertEquals(LocalDate(2026, 12, 14), WaitingOn.defaultFollowUp(LocalDate(2026, 12, 11)))
    // Wednesday's few days land on Saturday, so it's Monday.
    assertEquals(LocalDate(2026, 12, 14), WaitingOn.defaultFollowUp(today))
    assertEquals(WaitingOn.defaultFollowUp(today), WaitingOn.followUpOr(today, today))
    assertEquals(today.plus(7, DateTimeUnit.DAY), WaitingOn.followUpOr(today.plus(7, DateTimeUnit.DAY), today))
  }

  @Test
  fun the_draft_is_polite_and_only_text() {
    assertEquals(
      "Hi Prof. Ash,\n\nI wanted to follow up on my message from Monday, December 7 about the made up extension. When you have a moment, could you let me know where things stand?\n\nThank you,",
      WaitingOn.draft(wait),
    )
    assertEquals("Hello,", WaitingOn.greeting("HR"))
    assertEquals("Hello,", WaitingOn.greeting("my professor"))
    assertEquals("Following up: the made up extension", WaitingOn.subject(wait))
    assertEquals("Copied a follow-up for Prof. Ash. Nothing was sent.", WaitingOn.copied("Prof. Ash"))
  }

  @Test
  fun a_title_without_a_topic_gives_its_own_lowered() {
    val untitled = wait.copy(topic = null, title = "Hear back from Prof. Ash about The made up form.")
    assertEquals("The made up form", WaitingOn.topicOf(untitled.title))
    assertNull(WaitingOn.topicOf("Made up refund"))
    assertTrue(WaitingOn.draft(untitled).contains("about the made up form."))
    assertEquals("Hear back from Prof. Ash", WaitingOn.titleFor(" Prof. Ash ", " "))
    assertEquals("Hear back from Prof. Ash about the form", WaitingOn.titleFor("Prof. Ash", "the form"))
  }

  @Test
  fun the_nudge_and_row_say_the_pcs_words() {
    assertEquals(
      "Follow up with Prof. Ash? Say \"still waiting\" to check again in a few days, or \"draft follow up\" for a short note.",
      WaitingOn.nudgeMessage(wait),
    )
    assertEquals("Waiting on Prof. Ash until Fri, Dec 11", WaitingOn.detail(wait))
    assertEquals("Prof. Ash wrote back", WaitingOn.detail(wait.copy(repliedAt = LocalDateTime(2026, 12, 9, 9, 0))))
    assertNull(WaitingOn.detail(null))
    assertEquals("Still waiting on Prof. Ash. I'll check in Friday.", WaitingOn.stillWaiting("Prof. Ash", LocalDate(2026, 12, 11), today))
    assertEquals("Waiting on Prof. Ash: Made up form. I'll check in tomorrow.", WaitingOn.marked("Prof. Ash", "Made up form", LocalDate(2026, 12, 10), today))
    assertEquals("today", WaitingOn.whenOf(LocalDate(2026, 12, 1), today))
    assertEquals("Mon, Dec 21", WaitingOn.whenOf(LocalDate(2026, 12, 21), today))
    assertEquals("Waiting on  ·  2", WaitingOn.filterLabel(2))
    assertEquals("Waiting on", WaitingOn.filterLabel(0))
    assertEquals(LocalDateTime(2026, 12, 11, 10, 0), WaitingOn.nudgeAt(wait.followUpOn))
  }

  @Test
  fun a_wait_is_quiet_until_its_day() {
    assertFalse(wait.isDue(today))
    assertTrue(wait.isDue(LocalDate(2026, 12, 11)))
    assertTrue(wait.copy(repliedAt = LocalDateTime(2026, 12, 9, 9, 0)).isDue(today))
  }

  @Test
  fun short_replies_and_the_form_read_as_on_the_pc() {
    assertEquals(WaitingWord.StillWaiting, WaitingOn.parseWord("Still waiting"))
    assertEquals(WaitingWord.Draft, WaitingOn.parseWord("draft follow-up"))
    assertNull(WaitingOn.parseWord("still waiting for the bus"))
    assertEquals("Say who you're waiting on.", WaitingOn.problem(" ", null))
    assertEquals("That email doesn't look right. Leave it empty if you're not sure.", WaitingOn.problem("Prof. Ash", "ash"))
    assertNull(WaitingOn.problem("Prof. Ash", ""))
    assertEquals(
      listOf("In a few days, Mon, Dec 14", "Tomorrow", "Next week, Wed, Dec 16", "In two weeks, Wed, Dec 23"),
      WaitingOn.choices(today).map { it.first },
    )
  }

  @Test
  fun only_an_open_top_task_or_deadline_can_wait() {
    val task = ItemEntity(id = 7, kind = ItemKind.Task.name, title = "Made up task")
    assertTrue(WaitingOn.canWait(task))
    assertTrue(WaitingOn.canWait(task.copy(kind = ItemKind.Deadline.name)))
    assertFalse(WaitingOn.canWait(task.copy(kind = ItemKind.Reminder.name)))
    assertFalse(WaitingOn.canWait(task.copy(done = true)))
    assertFalse(WaitingOn.canWait(task.copy(canceled = true)))
    assertFalse(WaitingOn.canWait(task.copy(parentItemId = 3)))
  }

  @Test
  fun can_wait_reads_the_same_from_plain_fields() {
    assertTrue(WaitingOn.canWait(ItemKind.Task, done = false, canceled = false, isStep = false))
    assertTrue(WaitingOn.canWait(ItemKind.Deadline, done = false, canceled = false, isStep = false))
    assertFalse(WaitingOn.canWait(ItemKind.Event, done = false, canceled = false, isStep = false))
    assertFalse(WaitingOn.canWait(ItemKind.Task, done = true, canceled = false, isStep = false))
    assertFalse(WaitingOn.canWait(ItemKind.Task, done = false, canceled = true, isStep = false))
    assertFalse(WaitingOn.canWait(ItemKind.Task, done = false, canceled = false, isStep = true))
  }
}
