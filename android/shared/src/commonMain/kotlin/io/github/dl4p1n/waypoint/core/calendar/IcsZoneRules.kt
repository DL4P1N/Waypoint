package io.github.dl4p1n.waypoint.core.calendar

import io.github.dl4p1n.waypoint.core.time.IcsDates
import io.github.dl4p1n.waypoint.core.time.plusDays
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** Finds zones by the names calendars use. The PC's IcsZones (IcsTime.cs) knows the same names. */
internal object IcsZones {
  private const val MICROSOFT_ZONE = "tzone://Microsoft/"
  private const val MOST_MINUTES = 14 * 60

  private val shortName = Regex("^[A-Za-z]{1,3}$")
  private val offsetName = Regex("^(?:UTC|GMT)?([+-])([0-9]{1,2})(?::?([0-9]{2}))?$")

  /** What this phone would take as an offset and the PC doesn't, such as UT+2 or +02:00:30. */
  private val offsetLike = Regex("^(?:UTC|GMT|UT)?[+-]")

  /** The offset Windows shows in front of a zone's name: "(UTC-05:00) Eastern Time (US & Canada)". */
  private val shownOffset = Regex("^\\((?:UTC|GMT)(?:[+-][0-9]{1,2}[:.][0-9]{2})?\\) *")

  /**
   * A zone from a TZID: an IANA name (America/Chicago), a name from windows-zones.json ([listed]: Eastern Standard
   * Time, from Outlook, or Eastern Time (US & Canada)), an offset (GMT-0500), or any of those behind a path such as
   * "/mozilla.org/20050126_1/America/New_York". Null when none of those is known.
   */
  fun find(tzid: String, listed: Map<String, String>): TimeZone? {
    val name = tzid.trim().trim('"').trim()
    if (name.startsWith(MICROSOFT_ZONE, ignoreCase = true)) {
      // The other one, tzone://Microsoft/Custom, only means something with the file's own rules.
      return if (name.substring(MICROSOFT_ZONE.length).equals("Utc", ignoreCase = true)) TimeZone.UTC else null
    }
    val candidates = mutableListOf(name)
    if (name.startsWith("/")) {
      val parts = name.split('/').filter { it.isNotEmpty() }
      for (skip in parts.indices) candidates += parts.drop(skip).joinToString("/")
    }
    for (candidate in candidates) {
      // A short name is only what the shared list says: what else a system knows them as differs, and IST or BST is
      // more than one zone.
      if (!isShort(candidate)) (atOffset(candidate) ?: iana(candidate))?.let { return it }
      val key = if (isShort(candidate)) candidate.uppercase() else candidate.replace(shownOffset, "")
      listed[key]?.let { mapped -> iana(mapped)?.let { return it } }
    }
    return null
  }

  /**
   * EST, UTC, NZ or Z. A file's own rules for one come before the shared list, since EST can be a place that never
   * changes its clocks.
   */
  fun isShort(name: String) = shortName.matches(name)

  /** A zone that is always this far from UTC. Null past 14 hours, which no real zone is. */
  fun atOffset(minutes: Int): TimeZone? = when {
    minutes == 0 -> TimeZone.UTC
    minutes !in -MOST_MINUTES..MOST_MINUTES -> null
    else -> UtcOffset(minutes = minutes).asTimeZone()
  }

  /** GMT-0500, UTC+2, UTC-05:00 or +02:00. */
  private fun atOffset(name: String): TimeZone? {
    val match = offsetName.find(name) ?: return null
    fun part(group: Int) = match.groupValues[group].ifEmpty { "0" }.toInt()
    if (part(3) > 59) return null
    return atOffset((part(2) * 60 + part(3)) * if (match.groupValues[1] == "-") -1 else 1)
  }

  /** An IANA name. A name with a space is a Windows name, which only the shared list maps. */
  fun iana(name: String): TimeZone? =
    if (name.isBlank() || name.contains(' ') || offsetLike.containsMatchIn(name)) null else runCatching { TimeZone.of(name) }.getOrNull()
}

/**
 * One VTIMEZONE block: a zone's name, and its STANDARD and DAYLIGHT parts, each saying when the clocks change and to
 * what. Only read for a name Waypoint doesn't know, since a known zone's own rules are better. The PC's IcsZoneRules.cs
 * works the same way.
 */
internal class IcsZoneRules {
  var name = ""
  val parts = mutableListOf<IcsParser.RawEvent>()

  /** One time the clocks change, with the offsets from UTC before and after it in minutes. */
  private class Change(val at: Instant, val before: Int, val after: Int)

  /**
   * The zone these rules describe from [from] to [to]: a fixed offset, or the first zone in [known] whose clocks do the
   * same all that time. Null when the block has more in it than plain offsets with yearly rules, or no known zone does
   * the same.
   */
  fun find(from: Instant, to: Instant, known: Collection<String>, spend: (Long) -> Unit): TimeZone? {
    val first = from - DAYS_AROUND.days
    val last = to + DAYS_AROUND.days
    val changes = changes(first, last, spend)
    if (changes.isNullOrEmpty()) return null

    // Each week, and just before and after each change.
    val moments = generateSequence(first) { it + 7.days }.takeWhile { it <= last }.toMutableList()
    for (change in changes) if (change.at > first && change.at < last) moments += listOf(change.at - 1.minutes, change.at)

    val expected = moments.map { offsetAt(changes, it) }
    if (expected.distinct().size == 1) return IcsZones.atOffset(expected[0])
    for (name in known.distinct()) {
      spend(moments.size.toLong())
      val zone = IcsZones.iana(name) ?: continue
      if (moments.indices.all { zone.offsetAt(moments[it]).totalSeconds == expected[it] * 60 }) return zone
    }
    return null
  }

  private fun offsetAt(changes: List<Change>, at: Instant): Int = changes.lastOrNull { it.at <= at }?.after ?: changes[0].before

  /** Every change that matters between the two, soonest first, or null when a part can't be read. */
  private fun changes(first: Instant, last: Instant, spend: (Long) -> Unit): List<Change>? {
    val changes = mutableListOf<Change>()
    for (part in parts) {
      val start = IcsParser.dateTime(part.first("DTSTART")?.value?.trim().orEmpty())?.first ?: return null
      if (start.year < 1000) return null
      val before = offset(part.first("TZOFFSETFROM")?.value) ?: return null
      val after = offset(part.first("TZOFFSETTO")?.value) ?: return null
      fun moment(local: LocalDateTime) = local.toInstant(TimeZone.UTC) - before.minutes
      fun add(local: LocalDateTime) { changes += Change(moment(local), before, after) }

      val text = part.first("RRULE")?.value?.trim().orEmpty()
      if (text.isEmpty()) {
        add(start)
      } else {
        val rule = RecurrenceRule.parse(text, start.time)
        val until = rule.until?.let { written ->
          IcsDates.parseDate(written)?.let { LocalDateTime(it, LocalTime(23, 59, 59)) to false } ?: IcsParser.dateTime(written) ?: return null
        }
        if (!rule.supported || rule.frequency != Frequency.Yearly || rule.count != null) return null

        // Rules that ended keep their last change, which can be the one still in force.
        val firstLocal = first.toLocalDateTime(TimeZone.UTC)
        val from = until?.first?.takeIf { it < firstLocal } ?: firstLocal
        rule.dates(start.date, last.toLocalDateTime(TimeZone.UTC).date, from.date.plusDays(-400), spend) { date ->
          val local = LocalDateTime(date, start.time)
          val past = until != null && if (until.second) moment(local) > until.first.toInstant(TimeZone.UTC) else local > until.first
          if (!past) add(local)
          !past
        }
      }

      for (value in part.all("RDATE").flatMap { it.value.split(',') }) {
        spend(1)
        add(IcsParser.dateTime(value.trim())?.first?.takeIf { it.year >= 1000 } ?: return null)
      }
    }
    return changes.sortedBy { it.at }
  }

  companion object {
    /** The rules are checked this far on both sides of the window, so a yearly change is always among them. */
    private const val DAYS_AROUND = 200

    private val OFFSET = Regex("^([+-])([0-9]{2})([0-9]{2})(?:00)?$")

    /** TZOFFSETFROM or TZOFFSETTO, such as -0500, in minutes. */
    private fun offset(text: String?): Int? {
      val match = OFFSET.find(text?.trim().orEmpty()) ?: return null
      val minutes = match.groupValues[2].toInt() * 60 + match.groupValues[3].toInt()
      if (match.groupValues[3].toInt() > 59 || minutes > 14 * 60) return null
      return if (match.groupValues[1] == "-") -minutes else minutes
    }
  }
}
