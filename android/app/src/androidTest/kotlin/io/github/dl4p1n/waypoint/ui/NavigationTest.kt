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
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dl4p1n.waypoint.MainNavigation
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Pages
import io.github.dl4p1n.waypoint.Route
import io.github.dl4p1n.waypoint.ui.common.PageTags
import io.github.dl4p1n.waypoint.ui.settings.AboutTags
import io.github.dl4p1n.waypoint.ui.history.HistoryTags
import io.github.dl4p1n.waypoint.ui.settings.SettingsTags
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The page list and moving between pages. It only looks: nothing on the phone is changed. */
@RunWith(AndroidJUnit4::class)
class NavigationTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun show() = compose.setContent { WaypointTheme { MainNavigation() } }

  private fun goTo(route: Route) {
    compose.onNodeWithTag(PageTags.PAGE_LIST_BUTTON).performClick()
    compose.onNodeWithTag(NavTags.page(route)).performClick()
    compose.waitForIdle()
  }

  @Test
  fun the_pages_are_in_the_pc_order_without_budget() {
    assertEquals(listOf("To do", "Week", "Lists", "Notes", "History", "Settings", "Find anywhere"), Pages.map { it.label })
  }

  @Test
  fun the_app_opens_on_to_do_and_the_page_list_shows_every_page() {
    show()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Up next")

    compose.onNodeWithTag(PageTags.PAGE_LIST_BUTTON).performClick()

    Pages.forEach { compose.onNodeWithTag(NavTags.page(it.route)).assertExists() }
    compose.onNodeWithTag(NavTags.page(Route.Todo)).assertIsSelected()
    compose.onNodeWithText("Budget").assertDoesNotExist()
  }

  @Test
  fun a_page_shows_its_title_and_back_comes_home_to_to_do() {
    show()

    goTo(Route.History)
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("History")
    // History has its own page now: its search is there, whatever it holds.
    compose.onNodeWithTag(HistoryTags.SEARCH).assertExists()

    goTo(Route.Week)
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Week")

    Espresso.pressBack()
    compose.waitForIdle()
    compose.onNodeWithTag(PageTags.TITLE).assertTextEquals("Up next")
    compose.onNodeWithTag(PageTags.PAGE_LIST_BUTTON).performClick()
    compose.onNodeWithTag(NavTags.page(Route.Todo)).assertIsSelected()
  }

  @Test
  fun settings_has_its_sections_and_shows_the_font_license() {
    show()
    goTo(Route.Settings)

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
