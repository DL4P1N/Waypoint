package io.github.dl4p1n.waypoint.data

import io.github.dl4p1n.waypoint.core.FilterSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Filters the PC makes with a source this phone doesn't know (Class, Group) are left out instead of crashing To do. */
class TodoFilterEntityTest {
  private fun row(source: String) = TodoFilterEntity(id = 4, name = "Made-up filter", source = source, position = 2)

  @Test
  fun known_sources_read_as_filters() {
    assertEquals(FilterSource.Personal, row("Personal").toFilter()!!.source)
    assertEquals(FilterSource.Custom, row("Custom").toFilter()!!.source)
  }

  @Test
  fun the_pcs_class_and_group_filters_are_skipped() {
    assertNull(row("Class").toFilter())
    assertNull(row("Group").toFilter())
    assertNull(row("").toFilter())
  }
}
