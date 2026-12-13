package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlinx.serialization.json.Json

/** The files in shared/calendar, read straight from the repo: the very files the PC tests read, not a copy. */
object SharedFiles {
  val json = Json { ignoreUnknownKeys = false }

  fun text(path: String): String = RepoFiles.text("shared/calendar/$path")

  val rules: GuessRules by lazy { GuessRules.fromJson(text("runtime/rules.json")) }
  val windowsZones: WindowsZones by lazy { WindowsZones.fromJson(text("runtime/windows-zones.json")) }
  val guesser: EventGuesser by lazy { EventGuesser(rules) }
}
