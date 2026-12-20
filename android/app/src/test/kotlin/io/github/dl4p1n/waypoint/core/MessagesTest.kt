package io.github.dl4p1n.waypoint.core

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the bar and the notifications say, in the PC's words. */
class MessagesTest {
  private val today = LocalDate.of(2026, 11, 2)

  @Test
  fun action_messages_read_as_on_the_pc() {
    assertEquals("Marked Made up errand done", Messages.markedDone("Made up errand"))
    assertEquals("Deleted Made up errand", Messages.deleted("Made up errand"))
    assertEquals("Made up errand is back on the list", Messages.reopened("Made up errand"))
    assertEquals("No more reminders for Made up errand", Messages.noMoreReminders("Made up errand"))
    assertEquals("Renamed to Made up errand", Messages.renamed("Made up errand"))
    assertEquals("Moved Made up errand to Fri, Nov 6", Messages.moved("Made up errand", today.plusDays(4), null))
    assertEquals("Moved Made up errand to Fri, Nov 6 3:30 PM", Messages.moved("Made up errand", today.plusDays(4), LocalTime.of(15, 30)))
    assertEquals("Done: Made up errand", Messages.doneReply(Item(1, ItemKind.Task, "Made up errand")))
    assertEquals(
      "Done for this time. It comes back on its next date.",
      Messages.doneReply(Item(1, ItemKind.Task, "Made up errand", recurrence = Recurrence(RecurrenceUnit.Day))),
    )
    assertEquals("Back in 15 minutes: Made up errand", Messages.backIn(15, "Made up errand"))
  }
}
