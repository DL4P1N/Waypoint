package io.github.dl4p1n.waypoint.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.sync.engine.PairFlow
import io.github.dl4p1n.waypoint.sync.engine.PairOutcome
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.PairStep
import io.github.dl4p1n.waypoint.sync.engine.SyncStatus
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings, Sync with your PC, and each pairing step, with every line from docs/design/sync-design.md 6.4. */
@RunWith(AndroidJUnit4::class)
class SyncScreensTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val zone = ZoneOffset.UTC
  private val quarterPastThree = LocalDateTime.of(2026, 12, 8, 15, 15).toInstant(zone).toEpochMilli()

  private fun section(status: SyncStatus, onPair: () -> Unit = {}, onStop: () -> Unit = {}, onKeepSettings: (Boolean) -> Unit = {}) {
    var shown by mutableStateOf(status)
    compose.setContent { WaypointTheme { SyncSectionContent(shown, zone, onPair, onStop, onKeepSettings = onKeepSettings) } }
  }

  private fun paired(problem: String? = null, syncedAt: Long? = quarterPastThree, clockNote: Long? = null) =
    SyncStatus(PairState.PAIRED, "Desk PC", syncedAt, problem, clockNote)

  @Test
  fun off_says_everything_stays_here_and_offers_pairing() {
    var asked = 0
    section(SyncStatus(PairState.UNPAIRED, null, null, null, null), onPair = { asked++ })
    compose.onNodeWithText(SyncWords.SECTION).assertExists()
    compose.onNodeWithText("Sync is off. Everything stays on this phone.").assertExists()
    compose.onNodeWithText("Pair with your PC").performClick()
    assertEquals(1, asked)
  }

  @Test
  fun a_restored_phone_asks_to_pair_again() {
    section(SyncStatus(PairState.RESTORED, "Desk PC", null, "restored", null))
    compose.onNodeWithText("This phone was restored from a backup, so pair it with your PC again.").assertExists()
    compose.onNodeWithTag(SyncTags.PAIR).assertExists()
  }

  @Test
  fun a_removed_phone_says_so() {
    section(SyncStatus(PairState.UNPAIRED, null, null, "removed", null))
    compose.onNodeWithText("This phone was removed on your PC. Pair it again to sync.").assertExists()
  }

  @Test
  fun paired_shows_when_it_last_synced() {
    section(paired())
    compose.onNodeWithText("Synced with Desk PC at 3:15 PM.").assertExists()
    compose.onNodeWithText("Stop syncing with Desk PC").assertExists()
  }

  @Test
  fun not_near_the_pc() {
    section(paired(problem = "not_near"))
    compose.onNodeWithText("Not near your PC. Changes wait here and sync when you're back on its Wi-Fi.").assertExists()
  }

  @Test
  fun just_paired_and_not_synced_yet() {
    section(paired(syncedAt = null))
    compose.onNodeWithText("Paired with Desk PC. Your lists are being put together. The first time can take a minute.").assertExists()
  }

  @Test
  fun clocks_apart_and_refused_for_clocks() {
    section(paired(clockNote = 7))
    compose
      .onNodeWithText("This phone's clock and Desk PC's are 7 minutes apart. Sync still works, but which change is newest may come out wrong until they agree. Turn on Set time automatically on both.")
      .assertExists()
  }

  @Test
  fun clocks_a_day_apart() {
    section(paired(problem = "clocks"))
    compose.onNodeWithText("This phone's clock and Desk PC's are more than a day apart, so they won't sync until the clocks are right.").assertExists()
  }

  @Test
  fun an_update_on_either_side() {
    section(paired(problem = "update"))
    compose.onNodeWithText("Update Waypoint on your PC so they can sync again.").assertExists()
  }

  @Test
  fun an_update_on_this_phone() {
    section(paired(problem = "update_phone"))
    compose.onNodeWithText("Update Waypoint on this phone so they can sync again.").assertExists()
  }

  @Test
  fun stop_asks_first_and_cancel_keeps_syncing() {
    var stopped = 0
    section(paired(), onStop = { stopped++ })
    compose.onNodeWithTag(SyncTags.STOP).performClick()
    compose.onNodeWithText("Stop syncing? Everything stays on this phone and on your PC. They just stop sharing changes. You can pair again any time.").assertExists()
    compose.onNodeWithText("Cancel").performClick()
    assertEquals(0, stopped)
    compose.onNodeWithTag(SyncTags.STOP).performClick()
    compose.onNodeWithText("Stop syncing").performClick()
    assertEquals(1, stopped)
  }

  private val question =
    "Which settings do you want to keep? Some are different on this phone and on Desk PC. Everything else, such as your To do list, notes and lists, is kept from both."

  @Test
  fun settings_set_differently_ask_whose_to_keep() {
    val kept = ArrayList<Boolean>()
    section(paired().copy(settingsQuestion = true), onKeepSettings = { kept += it })
    compose.onNodeWithText(question).assertExists()
    compose.onNodeWithText("Your PC's settings").performClick()
    compose.onNodeWithText("This phone's settings").performClick()
    assertEquals(listOf(true, false), kept)
  }

  @Test
  fun the_settings_question_isnt_there_unless_theres_one_to_ask() {
    section(paired())
    compose.onNodeWithTag(SyncTags.SETTINGS_QUESTION).assertDoesNotExist()
    compose.onNodeWithTag(SyncTags.KEEP_PC).assertDoesNotExist()
    compose.onNodeWithTag(SyncTags.KEEP_PHONE).assertDoesNotExist()
  }

  @Test
  fun the_settings_answers_wait_while_a_sync_runs() {
    val kept = ArrayList<Boolean>()
    section(paired().copy(settingsQuestion = true, busy = true), onKeepSettings = { kept += it })
    compose.onNodeWithTag(SyncTags.KEEP_PC).assertIsNotEnabled().performClick()
    compose.onNodeWithTag(SyncTags.KEEP_PHONE).assertIsNotEnabled().performClick()
    assertEquals(emptyList<Boolean>(), kept)
  }

  @Test
  fun pairing_ends_with_the_settings_question_when_theres_one_and_then_the_closing_words() {
    var asking by mutableStateOf(true)
    val kept = ArrayList<Boolean>()
    compose.setContent {
      WaypointTheme {
        SyncPairContent(PairStep.Done("Desk PC"), {}, {}, {}, {}, {}, {}, {}, settingsQuestion = asking, onKeepSettings = { kept += it })
      }
    }
    compose.onNodeWithText(question).assertExists()
    compose.onNodeWithTag(SyncPairTags.CLOSE).assertDoesNotExist()
    compose.onNodeWithTag(SyncTags.KEEP_PHONE).performClick()
    assertEquals(listOf(false), kept)
    asking = false
    compose.waitForIdle()
    compose.onNodeWithTag(SyncTags.SETTINGS_QUESTION).assertDoesNotExist()
    compose.onNodeWithText("Paired with Desk PC. Your lists are being put together. The first time can take a minute.").assertExists()
    compose.onNodeWithTag(SyncPairTags.CLOSE).assertExists()
  }

  @Test
  fun the_settings_question_only_shows_once_paired() {
    compose.setContent { WaypointTheme { SyncPairContent(PairStep.Working("Desk PC"), {}, {}, {}, {}, {}, {}, {}, settingsQuestion = true) } }
    compose.onNodeWithText("Pairing with Desk PC...").assertExists()
    compose.onNodeWithTag(SyncTags.SETTINGS_QUESTION).assertDoesNotExist()
  }

  private fun pairScreen(step: PairStep, calls: MutableList<String> = ArrayList()) {
    compose.setContent {
      WaypointTheme {
        SyncPairContent(
          step = step,
          onScan = { calls += "scan" },
          onTypeInstead = { calls += "type" },
          onEdit = { calls += "edit:$it" },
          onSubmitTyped = { calls += "next" },
          onConfirm = { calls += "pair" },
          onCancel = { calls += "cancel" },
          onClose = { calls += "close" },
        )
      }
    }
  }

  @Test
  fun before_scanning() {
    val calls = ArrayList<String>()
    pairScreen(PairStep.Start(), calls)
    compose.onNodeWithText("On your PC, open Waypoint, go to Settings, then Sync, and choose Pair a phone. Then scan the code it shows.").assertExists()
    compose.onNodeWithText("Scan the code").performClick()
    compose.onNodeWithText("Type the code instead").performClick()
    assertEquals(listOf("scan", "type"), calls)
  }

  @Test
  fun typing_the_code() {
    val calls = ArrayList<String>()
    pairScreen(PairStep.Typing(note = SyncWords.NO_SCANNER), calls)
    compose.onNodeWithText("This phone can't scan codes. Type the code instead.").assertExists()
    compose.onNodeWithText(SyncWords.TYPE_NOTE).assertExists()
    compose.onNodeWithText("Next").assertIsNotEnabled()
    compose.onNodeWithTag(SyncPairTags.CODE).performTextInput("1WF2")
    assertTrue(calls.contains("edit:1WF2"))
  }

  @Test
  fun a_code_that_isnt_right() {
    pairScreen(PairStep.Typing("1WF2-TF2B", SyncWords.CODE_MALFORMED))
    compose.onNodeWithText("That code isn't quite right. It's 16 letters and numbers, as your PC shows it.").assertExists()
  }

  @Test
  fun the_question_before_pairing() {
    val calls = ArrayList<String>()
    pairScreen(PairStep.Confirm("Desk PC", null, ByteArray(10)), calls)
    compose
      .onNodeWithText(
        "Pair with Desk PC? Your phone and this PC will keep the same To do list, reminders and History. They talk only to each other, over your Wi-Fi, encrypted. Nothing goes to an account or anyone else's server."
      )
      .assertExists()
    compose.onNodeWithText("Cancel").performClick()
    compose.onNodeWithText("Pair").performClick()
    assertEquals(listOf("cancel", "pair"), calls)
  }

  @Test
  fun pairing_then_paired() {
    pairScreen(PairStep.Working("Desk PC"))
    compose.onNodeWithText("Pairing with Desk PC...").assertExists()
  }

  @Test
  fun paired_after_pairing() {
    val calls = ArrayList<String>()
    pairScreen(PairStep.Done("Desk PC"), calls)
    compose.onNodeWithText("Paired with Desk PC. Your lists are being put together. The first time can take a minute.").assertExists()
    compose.onNodeWithText("Close").performClick()
    assertEquals(listOf("close"), calls)
  }

  @Test
  fun every_problem_has_its_words() {
    val problems =
      listOf(
        "Couldn't reach your PC. Make sure Waypoint is open on it and both are on the same Wi-Fi, then try again.",
        "That code has run out. Show a new one on your PC and scan it again.",
        "That code was already used. Show a new one on your PC.",
        "This isn't the PC that made the code, so nothing was sent.",
        "This phone was removed on your PC. Pair it again to sync.",
        "Update Waypoint on your PC so they can sync again.",
        "Update Waypoint on this phone so they can sync again.",
      )
    var step by mutableStateOf<PairStep>(PairStep.Problem(problems.first()))
    val calls = ArrayList<String>()
    compose.setContent { WaypointTheme { SyncPairContent(step, {}, {}, {}, {}, {}, { calls += "again" }, {}) } }
    for (words in problems) {
      step = PairStep.Problem(words)
      compose.waitForIdle()
      compose.onNodeWithText(words).assertExists()
    }
    compose.onNodeWithText("Try again").performClick()
    assertEquals(listOf("again"), calls)
  }

  @Test
  fun the_flow_reads_a_code_and_pairs() {
    var asked = 0
    val flow =
      PairFlow(
        pair = { asked++; PairOutcome.Paired("Desk PC") },
        pairTyped = { PairOutcome.Problem(SyncWords.UNREACHABLE) },
        scope = CoroutineScope(Dispatchers.Main),
        nowSeconds = { 1796745900 },
      )
    var step by mutableStateOf<PairStep>(flow.step.value)
    compose.setContent { WaypointTheme { SyncPairContent(step, {}, flow::typeInstead, flow::edit, flow::submitTyped, flow::confirm, flow::cancel, {}) } }
    flow.scanned("https://example.invalid/not-a-code")
    step = flow.step.value
    compose.onNodeWithText("That isn't a Waypoint pairing code. On your PC, choose Pair a phone and scan the code it shows.").assertExists()
    flow.scanned(QR.replace("e=1796746500", "e=1796745900"))
    step = flow.step.value
    compose.onNodeWithText("That code has run out. Show a new one on your PC and scan it again.").assertExists()
    flow.scanned(QR)
    step = flow.step.value
    compose.onNodeWithText("Pair").performClick()
    compose.waitUntil(5_000) { flow.step.value is PairStep.Done }
    step = flow.step.value
    compose.onNodeWithText("Paired with Desk PC. Your lists are being put together. The first time can take a minute.").assertExists()
    assertEquals(1, asked)
    // A typed code that's too short says so, and one that's right asks before pairing.
    flow.typeInstead()
    flow.edit("1WF2-TF2B")
    flow.submitTyped()
    assertEquals(SyncWords.CODE_MALFORMED, (flow.step.value as PairStep.Typing).error)
    flow.edit("1wf2 tf2b b9mq h1wp")
    flow.submitTyped()
    assertEquals(SyncWords.YOUR_PC, (flow.step.value as PairStep.Confirm).pcName)
  }

  companion object {
    const val QR =
      "waypoint://pair?v=1&g=EBESExQVFhcYGRobHB0eHw&d=3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b&n=Desk%20PC&f=UALqpJyj85wEmMy_64WYVvPlRF2Kr1Mdvc0E4ShfCqM&k=oKGio6SlpqeoqaqrrK2ur7CxsrO0tba3uLm6u7y9vr8&i=AQIDBAUGBwg&a=192.168.1.20,100.101.102.103&p=5281&e=1796746500"
  }
}
