package io.github.dl4p1n.waypoint.core.calendar

import android.content.res.AssetManager

/**
 * Reads the files from shared/calendar/runtime, which the build packs into the app's assets. The PC packs the same
 * files into Waypoint.Core. Everything else in this package is plain Kotlin and never touches Android.
 */
object SharedCalendarFiles {
  fun read(assets: AssetManager, fileName: String): String =
    assets.open(fileName).use { it.readBytes().toString(Charsets.UTF_8) }

  fun rules(assets: AssetManager): GuessRules = GuessRules.fromJson(read(assets, "rules.json"))

  fun windowsZones(assets: AssetManager): WindowsZones = WindowsZones.fromJson(read(assets, "windows-zones.json"))
}
