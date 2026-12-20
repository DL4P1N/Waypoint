package io.github.dl4p1n.waypoint.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeRight
import io.github.dl4p1n.waypoint.ui.budget.BudgetTags
import io.github.dl4p1n.waypoint.budget.BudgetSection
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.MainNavigation
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.capture.CaptureActivity
import io.github.dl4p1n.waypoint.ui.edit.EditTags
import io.github.dl4p1n.waypoint.ui.todo.TodoTags
import io.github.dl4p1n.waypoint.ui.todo.UiMessage
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithContentDescription
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Pages
import io.github.dl4p1n.waypoint.MoreItem
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.ui.home.HomeTags
import androidx.compose.ui.test.assertIsNotSelected
import io.github.dl4p1n.waypoint.ui.common.LocalReducedMotion
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.settings.AboutTags
import io.github.dl4p1n.waypoint.ui.history.HistoryTags
import io.github.dl4p1n.waypoint.ui.settings.SettingsTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The bottom bar, More's sheet and moving between pages. It only looks: nothing on the phone is changed. */
@RunWith(AndroidJUnit4::class)
class NavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun show() = compose.setContent { WaypointTheme { MainNavigation() } }

  private fun tab(tab: Tab) {
    compose.onNodeWithTag(NavTags.tab(tab)).performClick()
    compose.waitForIdle()
  }

  private fun more(item: MoreItem) {
    tab(Tab.More)
    compose.onNodeWithTag(NavTags.more(item)).performClick()
    compose.waitForIdle()
  }

  @Test
  fun every_page_has_a_way_in() {
    val reachable = Tab.entries.mapNotNull { it.route } + MoreItem.entries.map { it.route }
    assertEquals(Pages.map { it.route }.toSet(), reachable.toSet())
  }

  @Test
  fun the_app_opens_on_home_with_the_bar() {
    show()
    compose.onNodeWithTag(HomeTags.LIST).assertExists()
    Tab.entries.forEach { compose.onNodeWithTag(NavTags.tab(it)).assertExists() }
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()
    compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsNotSelected()
  }

  @Test
  fun the_bars_buttons_are_named_tabs_with_their_labels_hidden() {
    show()
    for (tab in Tab.entries) {
      compose.onNodeWithTag(NavTags.tab(tab)).assert(hasContentDescription(tab.label)).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    }
    // At rest the bar is icons only: no label is said twice or shown as its own text.
    compose.onNode(hasText("Budget") and hasAnyAncestor(hasTestTag(NavTags.BOTTOM_BAR)), useUnmergedTree = true).assertDoesNotExist()
  }

  /** A swipe's fling settles over a few frames; under a busy full run that can outlast one waitForIdle. The swipes go low on the page:
   *  in a full run earlier tests leave enough groups that To do's chip row scrolls, and a sideways scroll there wins over the pager. */
  private fun awaitSelected(tab: Tab) {
    compose.waitUntil(5_000) {
      compose.onAllNodes(hasTestTag(NavTags.tab(tab)) and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().isNotEmpty()
    }
  }

  @Test
  fun a_swipe_turns_home_to_to_do_and_back_comes_home() {
    show()
    compose.onNodeWithTag(NavTags.PAGES).performTouchInput { swipe(Offset(width * 0.9f, height * 0.85f), Offset(width * 0.1f, height * 0.85f), 200) }
    awaitSelected(Tab.Todo)
    compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsSelected()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsNotSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")

    compose.onNodeWithTag(NavTags.PAGES).performTouchInput { swipe(Offset(width * 0.1f, height * 0.85f), Offset(width * 0.9f, height * 0.85f), 200) }
    awaitSelected(Tab.Home)

    tab(Tab.Week)
    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(HomeTags.LIST).assertExists()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()
  }

  @Test
  fun dragging_along_the_bar_to_week_opens_week() {
    show()
    compose.onNodeWithTag(NavTags.BAR_TRACK).performTouchInput {
      // From Home's middle (a tenth of the way) to Week's (halfway), a little at a time.
      down(Offset(width * 0.1f, centerY))
      for (step in 1..10) moveTo(Offset(width * (0.1f + 0.04f * step), centerY))
      up()
    }
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.tab(Tab.Week)).assertIsSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Week")
  }

  @Test
  fun a_sideways_swipe_on_budgets_choices_keeps_budget() {
    show()
    tab(Tab.Budget)
    compose.onNodeWithTag(BudgetTags.section(BudgetSection.entries[1])).performTouchInput { swipeRight() }
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.tab(Tab.Budget)).assertIsSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Budget")
  }

  @Test
  fun the_bar_switches_pages_and_back_comes_home() {
    show()

    tab(Tab.Todo)
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")
    compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsSelected()

    tab(Tab.Week)
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Week")

    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(HomeTags.LIST).assertExists()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()
  }

  @Test
  fun more_lifts_its_sheet_and_opens_the_rest() {
    show()
    tab(Tab.More)
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertExists()
    compose.onNodeWithTag(NavTags.tab(Tab.More)).assertIsSelected()
    MoreItem.entries.forEach { compose.onNodeWithTag(NavTags.more(it)).assertExists() }

    compose.onNodeWithTag(NavTags.more(MoreItem.History)).performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertDoesNotExist()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("History")
    // History has its own page now: its search is there, whatever it holds.
    compose.onNodeWithTag(HistoryTags.SEARCH).assertExists()
    // A page from More lights More.
    compose.onNodeWithTag(NavTags.tab(Tab.More)).assertIsSelected()

    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(HomeTags.LIST).assertExists()
  }

  @Test
  fun back_and_the_dimmed_page_close_more() {
    show()
    tab(Tab.More)
    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertDoesNotExist()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()

    tab(Tab.More)
    compose.onNodeWithTag(NavTags.SCRIM).performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertDoesNotExist()

    // More again closes it too.
    tab(Tab.More)
    tab(Tab.More)
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertDoesNotExist()
  }

  @Test
  fun a_screen_opened_over_a_page_has_the_whole_screen() {
    show()
    more(MoreItem.Lists)
    compose.onNodeWithTag(NavTags.BOTTOM_BAR).assertExists()
    compose.onNodeWithText("Shopping").performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.BOTTOM_BAR).assertDoesNotExist()
    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.BOTTOM_BAR).assertExists()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Lists")
  }

  @Test
  fun settings_has_its_sections_and_shows_the_font_license() {
    show()
    more(MoreItem.Settings)

    for (section in listOf("Look", "Work hours", "Schedule", "Bedtime", "Feedback", "Backup", "About")) {
      compose.onNodeWithTag(SettingsTags.LIST).performScrollToNode(androidx.compose.ui.test.hasText(section))
      compose.onNodeWithText(section).assertExists()
    }
    compose.onNodeWithTag(SettingsTags.LIST).performScrollToNode(hasTestTag(AboutTags.FONT_LICENSE))
    compose.onNodeWithTag(AboutTags.VERSION).assertExists()
    compose.onNodeWithTag(AboutTags.FONT_LICENSE).performClick()
    compose.onNodeWithTag(AboutTags.LICENSE_TEXT).assertExists()
    compose.onNodeWithText("SIL OPEN FONT LICENSE", substring = true).assertExists()
  }

  @Test
  fun a_message_from_elsewhere_shows_on_the_page_showing_and_on_no_other() {
    show()
    // To do and Week both have a To do model, kept alive by the pager.
    tab(Tab.Todo)
    tab(Tab.Week)
    val words = "Made up message for the page showing"
    WaypointApp.of(compose.activity).messages.say(UiMessage(words))

    compose.waitUntil(5_000) { compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size == 1 }
    tab(Tab.Todo)
    compose.onNodeWithText(words).assertDoesNotExist()
    tab(Tab.Week)
    compose.onNodeWithText(words).assertExists()
  }

  @Test
  fun a_page_picked_on_the_bar_during_a_swipe_wins() {
    show()
    val pages = compose.onNodeWithTag(NavTags.PAGES)
    // Every touch goes through the pages' node, so the fingers are one gesture; the bar is found from there.
    val budget = compose.onNodeWithTag(NavTags.tab(Tab.Budget)).fetchSemanticsNode().boundsInRoot.center - pages.fetchSemanticsNode().boundsInRoot.topLeft
    // A finger drags Home toward To do and stays down...
    pages.performTouchInput {
      down(0, center)
      moveBy(0, Offset(-width / 4f, 0f))
    }
    compose.waitForIdle()
    // ...while another taps Budget on the bar...
    pages.performTouchInput {
      down(1, budget)
      up(1)
    }
    compose.waitForIdle()
    // ...then the first lets go, flinging on toward To do.
    pages.performTouchInput {
      moveBy(0, Offset(-width / 4f, 0f))
      up(0)
    }
    compose.waitForIdle()

    compose.onNodeWithTag(NavTags.tab(Tab.Budget)).assertIsSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Budget")
  }

  /** Where the pages stand: 0 on Home, 1 on To do, 1.5 half way from To do to Week. */
  private fun pagerAt(): Float {
    val pages = compose.onNodeWithTag(NavTags.PAGES).fetchSemanticsNode()
    return pages.config[SemanticsProperties.HorizontalScrollAxisRange].value() / pages.size.width
  }

  /** The app and the pager agree: [tab] is lit, its page's name at the top, and the pager rests exactly on it. */
  private fun assertOn(tab: Tab, title: String) {
    compose.onNodeWithTag(NavTags.tab(tab)).assertIsSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals(title)
    assertEquals(tab.ordinal.toFloat(), pagerAt(), 0.001f)
  }

  /** A flick from Home toward To do, low on the page, that lifts well before half way. */
  private fun shortFlick() =
    compose.onNodeWithTag(NavTags.PAGES).performTouchInput { swipe(Offset(width * 0.7f, height * 0.85f), Offset(width * 0.4f, height * 0.85f), 80) }

  @Test
  fun a_short_flick_that_lifts_before_half_way_turns_the_page_and_the_bar_knows() {
    show()
    compose.mainClock.autoAdvance = false
    shortFlick()
    assertTrue("The finger lifted before half way", pagerAt() < 0.5f)
    compose.mainClock.autoAdvance = true
    awaitSelected(Tab.Todo)
    compose.waitForIdle()
    assertOn(Tab.Todo, "To do")

    // The bar knows it left Home, so Home on the bar goes back.
    tab(Tab.Home)
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()
    assertEquals(0f, pagerAt(), 0.001f)
  }

  @Test
  fun more_tapped_while_a_swipe_settles_stays_open_over_the_page_it_settles_on() {
    show()
    compose.mainClock.autoAdvance = false
    shortFlick()
    // Into the fling, and not yet there.
    compose.mainClock.advanceTimeBy(48)
    compose.onNodeWithTag(NavTags.tab(Tab.More)).performClick()
    compose.mainClock.advanceTimeByFrame()
    assertTrue("More was tapped mid-swipe, at ${pagerAt()}", pagerAt() > 0f && pagerAt() < 1f)
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()

    compose.onNodeWithTag(NavTags.MORE_SHEET).assertExists()
    compose.onNodeWithTag(NavTags.tab(Tab.More)).assertIsSelected()
    assertEquals(1f, pagerAt(), 0.001f)
    tab(Tab.More)
    compose.onNodeWithTag(NavTags.MORE_SHEET).assertDoesNotExist()
    assertOn(Tab.Todo, "To do")
  }

  @Test
  fun more_tapped_with_a_finger_on_the_pages_leaves_them_on_a_page() {
    show()
    val pages = compose.onNodeWithTag(NavTags.PAGES)
    val more = compose.onNodeWithTag(NavTags.tab(Tab.More)).fetchSemanticsNode().boundsInRoot.center - pages.fetchSemanticsNode().boundsInRoot.topLeft
    pages.performTouchInput {
      down(0, Offset(width * 0.9f, height * 0.85f))
      moveBy(0, Offset(-width * 0.35f, 0f))
    }
    compose.waitForIdle()
    pages.performTouchInput {
      down(1, more)
      up(1)
    }
    compose.waitForIdle()
    pages.performTouchInput {
      moveBy(0, Offset(-width * 0.35f, 0f))
      up(0)
    }
    compose.waitForIdle()

    compose.onNodeWithTag(NavTags.MORE_SHEET).assertExists()
    tab(Tab.More)
    assertOn(Tab.Todo, "To do")
  }

  @Test
  fun a_pick_while_the_pages_slide_to_another_ends_on_the_pick() {
    // With the phone's animations off there's no slide to catch half way.
    compose.setContent { CompositionLocalProvider(LocalReducedMotion provides false) { WaypointTheme { MainNavigation() } } }
    tab(Tab.Todo)
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag(NavTags.tab(Tab.Budget)).performClick()
    while (pagerAt() < 1.5f) compose.mainClock.advanceTimeByFrame()
    // Week is going by: already the nearest page, but not rested on.
    compose.onNodeWithTag(NavTags.tab(Tab.Week)).performClick()
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()

    assertOn(Tab.Week, "Week")
  }

  @Test
  fun budget_drawn_for_the_first_time_on_the_way_does_not_take_the_pages_to_itself() {
    compose.setContent { CompositionLocalProvider(LocalReducedMotion provides false) { WaypointTheme { MainNavigation() } } }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag(NavTags.tab(Tab.Budget)).performClick()
    while (pagerAt() < 1.5f) compose.mainClock.advanceTimeByFrame()
    compose.onNodeWithTag(NavTags.tab(Tab.Week)).performClick()
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()

    assertOn(Tab.Week, "Week")
  }

  @Test
  fun something_shared_while_editing_keeps_the_edit_and_waits_in_to_dos_box() {
    show()
    tab(Tab.Week)
    tab(Tab.Todo)
    compose.onNodeWithTag(TodoTags.ADD).performClick()
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(EditTags.TITLE)).fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag(EditTags.TITLE).performTextInput("Made up half-typed title")
    try {
      CaptureActivity.pending.value = "Made up shared line"
      compose.waitForIdle()

      // The edit stays, with what was typed.
      compose.onNodeWithTag(EditTags.TITLE).assert(hasText("Made up half-typed title"))
      compose.onNodeWithContentDescription("Back").performClick()
      compose.waitForIdle()

      // Back from it is To do, with the shared line in its box.
      compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsSelected()
      compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(TodoTags.CAPTURE) and hasText("Made up shared line")).fetchSemanticsNodes().isNotEmpty() }
    } finally {
      CaptureActivity.pending.value = null
    }
  }

  @Test
  fun something_shared_with_a_list_open_keeps_the_list_and_to_do_is_under_it() {
    show()
    more(MoreItem.Lists)
    compose.onNodeWithText("Shopping").performClick()
    compose.waitForIdle()
    try {
      CaptureActivity.pending.value = "Made up shared line"
      compose.waitForIdle()

      // The list stays open, over To do.
      compose.onNodeWithTag(NavTags.BOTTOM_BAR).assertDoesNotExist()
      Espresso.pressBack()
      compose.waitForIdle()
      compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsSelected()
      compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")
    } finally {
      CaptureActivity.pending.value = null
    }
  }
}
