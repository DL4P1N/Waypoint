package io.github.dl4p1n.waypoint.core.calendar

import kotlinx.serialization.json.Json

/**
 * The files in shared/calendar, read straight from the repo: build.gradle.kts adds that folder to the JVM tests'
 * resources, so these are the very files the PC tests read, not a copy.
 */
object SharedFiles {
  val json = Json { ignoreUnknownKeys = false }

  fun text(path: String): String {
    val stream = SharedFiles::class.java.getResourceAsStream("/$path") ?: error("$path isn't in shared/calendar")
    return stream.use { it.readBytes().toString(Charsets.UTF_8) }
  }

  val rules: GuessRules by lazy { GuessRules.fromJson(text("runtime/rules.json")) }
  val windowsZones: WindowsZones by lazy { WindowsZones.fromJson(text("runtime/windows-zones.json")) }
  val guesser: EventGuesser by lazy { EventGuesser(rules) }
}
