package io.github.dl4p1n.waypoint.evening

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/** Posting what's due: a bedtime stage goes quietly while the paired PC shows its own; summaries go as usual. */
class EveningNoticesTest {
  private val stage = EveningNotice.Stage(BedtimeTask.HeadsUp, "Bedtime soon", "Made up text", LocalDate(2026, 12, 8), saveSpot = false, step = null)
  private val summary = EveningNotice.Summary(Briefing.MORNING_TITLE, "Due today: Made up essay", week = false)

  private class Kept : EveningNotices {
    val sent = ArrayList<Pair<EveningNotice, Boolean>>()

    override fun stage(stage: EveningNotice.Stage, quiet: Boolean) {
      sent += stage to quiet
    }

    override fun summary(summary: EveningNotice.Summary) {
      sent += summary to false
    }
  }

  @Test
  fun a_stage_is_quiet_while_the_pc_shows_its_own() = runBlocking {
    val kept = Kept()
    var asked = 0
    EveningNotices.post(listOf(summary, stage), kept) {
      asked++
      true
    }
    assertEquals(listOf<Pair<EveningNotice, Boolean>>(summary to false, stage to true), kept.sent)
    // Asked once, for the stage only.
    assertEquals(1, asked)
  }

  @Test
  fun a_stage_buzzes_when_the_pc_isnt_in_use_or_cant_be_asked() = runBlocking {
    val kept = Kept()
    EveningNotices.post(listOf(stage), kept) { false }
    EveningNotices.post(listOf(stage), kept) { error("no PC") }
    assertEquals(listOf<Pair<EveningNotice, Boolean>>(stage to false, stage to false), kept.sent)
  }
}
