package io.github.dl4p1n.waypoint

import org.junit.Assert.assertEquals
import org.junit.Test

class TabsTest {
  @Test
  fun the_bar_has_the_approved_five_in_order() {
    assertEquals(listOf("Home", "To do", "Week", "Budget", "More"), Tab.entries.map { it.label })
  }

  @Test
  fun each_page_lights_its_own_button_and_mores_pages_light_more() {
    assertEquals(Tab.Home, Tab.of(Route.Home))
    assertEquals(Tab.Todo, Tab.of(Route.Todo))
    assertEquals(Tab.Week, Tab.of(Route.Week))
    assertEquals(Tab.Budget, Tab.of(Route.Budget))
    for (route in listOf(Route.Lists, Route.Notes, Route.History, Route.Settings, Route.Bedtime, Route.Find)) assertEquals(Tab.More, Tab.of(route))
  }

  @Test
  fun more_groups_plan_and_keep_as_the_mockup() {
    assertEquals(listOf("Waiting on", "Bedtime"), MoreItem.Plan.map { it.label })
    assertEquals(listOf("Lists", "Notes", "History"), MoreItem.Keep.map { it.label })
  }
}
