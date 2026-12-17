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
import androidx.compose.ui.test.swipeRight
import io.github.dl4p1n.waypoint.ui.budget.BudgetTags
import io.github.dl4p1n.waypoint.budget.BudgetSection
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.MainNavigation
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Pages
import io.github.dl4p1n.waypoint.MoreItem
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.ui.home.HomeTags
import androidx.compose.ui.test.assertIsNotSelected
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.settings.AboutTags
import io.github.dl4p1n.waypoint.ui.history.HistoryTags
import io.github.dl4p1n.waypoint.ui.settings.SettingsTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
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

  @Test
  fun a_swipe_turns_home_to_to_do_and_back_comes_home() {
    show()
    compose.onNodeWithTag(NavTags.PAGES).performTouchInput { swipeLeft() }
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.tab(Tab.Todo)).assertIsSelected()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsNotSelected()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("To do")

    compose.onNodeWithTag(NavTags.PAGES).performTouchInput { swipeRight() }
    compose.waitForIdle()
    compose.onNodeWithTag(NavTags.tab(Tab.Home)).assertIsSelected()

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
}
