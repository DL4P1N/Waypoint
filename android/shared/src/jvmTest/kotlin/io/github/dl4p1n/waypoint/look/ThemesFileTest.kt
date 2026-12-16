package io.github.dl4p1n.waypoint.look

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The shared palette is shared/look/themes.json, value for value, and keeps the file's contrast rules. */
class ThemesFileTest {
  private val file = Json.parseToJsonElement(RepoFiles.text("shared/look/themes.json")).jsonObject
  private val entries = file.getValue("backgrounds").jsonArray.map { it.jsonObject }

  private fun hex(argb: Long) = "#%06X".format(argb and 0xFFFFFF)

  private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

  @Test
  fun the_backgrounds_are_the_files_in_its_order() {
    assertEquals(entries.map { it.str("name") }, Backgrounds.all.map { it.name })
    assertEquals(file.str("default"), Backgrounds.Default.name)
  }

  @Test
  fun every_colour_matches_the_file() {
    for ((entry, bg) in entries.zip(Backgrounds.all)) {
      val ours =
        mapOf(
          "label" to bg.label,
          "background" to hex(bg.background),
          "surface" to hex(bg.surface),
          "surfaceHover" to hex(bg.surfaceHover),
          "rule" to hex(bg.rule),
          "inputBorder" to hex(bg.inputBorder),
          "primaryText" to hex(bg.primaryText),
          "secondaryText" to hex(bg.secondaryText),
          "quietText" to hex(bg.quietText),
          "focusOutline" to hex(bg.focusOutline),
          "scrollThumb" to hex(bg.scrollThumb),
          "scrollThumbHover" to hex(bg.scrollThumbHover),
          "urgent" to hex(bg.urgent),
          "soon" to hex(bg.soon),
          "money" to hex(bg.money),
          "onAccent" to hex(bg.onAccent),
        )
      for ((key, value) in ours) assertEquals(entry.str(key).uppercase(), value.uppercase(), "${bg.name}.$key")
      assertEquals(entry.getValue("dark").jsonPrimitive.boolean, bg.dark, "${bg.name}.dark")
      val accents = entry.getValue("accents").jsonObject
      assertEquals(accents.keys.toList(), Accent.entries.map { it.key }, "${bg.name} accents")
      for (accent in Accent.entries) assertEquals(accents.getValue(accent.key).jsonPrimitive.content.uppercase(), hex(bg.accent(accent)), "${bg.name}.${accent.key}")
    }
  }

  @Test
  fun the_files_contrast_rules_hold() {
    for (bg in Backgrounds.all) {
      for (back in listOf(bg.background, bg.surface, bg.surfaceHover)) {
        for (word in listOf(bg.primaryText, bg.secondaryText, bg.quietText, bg.urgent)) atLeast(4.5, word, back, bg)
      }
      for (back in listOf(bg.background, bg.surface)) {
        for (mark in Accent.entries.map(bg::accent) + listOf(bg.inputBorder, bg.soon, bg.money)) atLeast(3.0, mark, back, bg)
      }
      for (accent in Accent.entries) atLeast(4.5, bg.onAccent, bg.accent(accent), bg)
    }
  }

  @Test
  fun every_look_keeps_its_marks_readable() {
    for (bg in Backgrounds.all) for (accent in Accent.entries) {
      val look = Look(bg, accent)
      for (back in listOf(bg.background, bg.surface)) for (mark in listOf(look.urgent, look.soon, look.money, look.accentColor)) atLeast(3.0, mark, back, bg)
    }
  }

  @Test
  fun a_saved_name_finds_its_background_and_anything_else_is_black() {
    assertEquals(Backgrounds.Sepia, Backgrounds.find("sepia"))
    assertEquals(Backgrounds.Light, Backgrounds.find(" Light "))
    assertEquals(Backgrounds.Black, Backgrounds.find(null))
    assertEquals(Backgrounds.Black, Backgrounds.find("purple"))
  }

  private fun atLeast(ratio: Double, a: Long, b: Long, bg: Background) {
    val got = contrast(a, b)
    assertTrue(got >= ratio, "${bg.name}: ${hex(a)} on ${hex(b)} is $got, needs $ratio")
  }

  private fun contrast(a: Long, b: Long): Double {
    val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (light + 0.05) / (dark + 0.05)
  }

  private fun luminance(argb: Long): Double {
    fun channel(shift: Int): Double {
      val c = ((argb shr shift) and 0xFF) / 255.0
      return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
  }
}
