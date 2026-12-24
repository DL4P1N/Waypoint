package io.github.dl4p1n.waypoint.evening

import io.github.dl4p1n.waypoint.data.StoredForms
import kotlin.math.floor
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The bedtime values Settings can change, as the PC's BedtimeChoices. A null field keeps the base value. They're kept
 * under the synced preference bedtime_choices, written the way the PC writes them (System.Text.Json's default: every
 * property by its C# name, nulls included), so either app reads the other's.
 */
data class BedtimeChoices(
  val sleepHours: Double? = null,
  val readyMinutes: Int? = null,
  val latestBedtime: String? = null,
  val eveningStep: Boolean? = null,
  val windDownStep: Boolean? = null,
  val routineSteps: List<String>? = null,
  val quietAfterWrapUp: Boolean? = null,
  val lateCheckIns: Boolean? = null,
  val eveningStepName: String? = null,
  val windDownStepName: String? = null,
) {
  /** The base settings with these choices on top. Turning a wind-down step back on uses the base's timing, or the default. */
  fun applyTo(base: BedtimeSettings): BedtimeSettings =
    base.copy(
      sleepHours = sleepHours ?: base.sleepHours,
      readyMinutes = readyMinutes ?: base.readyMinutes,
      latestBedtime = parseTime(latestBedtime) ?: base.latestBedtime,
      eveningStepMinutes =
        when (eveningStep) {
          true -> base.eveningStepMinutes ?: DEFAULTS.eveningStepMinutes
          false -> null
          null -> base.eveningStepMinutes
        },
      windDownStepMinutes =
        when (windDownStep) {
          true -> base.windDownStepMinutes ?: DEFAULTS.windDownStepMinutes
          false -> null
          null -> base.windDownStepMinutes
        },
      eveningStepName = cleanName(eveningStepName) ?: base.eveningStepName,
      windDownStepName = cleanName(windDownStepName) ?: base.windDownStepName,
      routineSteps = routineSteps ?: base.routineSteps,
      quietAfterWrapUp = quietAfterWrapUp ?: base.quietAfterWrapUp,
      lateCheckIns = lateCheckIns ?: base.lateCheckIns,
    )

  /** Why these can't be saved, or null if they're fine. The PC's words. */
  fun problem(): String? {
    sleepHours?.let { if (it < MIN_SLEEP_HOURS || it > MAX_SLEEP_HOURS) return "Sleep has to be between 5 and 12 hours." }
    readyMinutes?.let { if (it < 0 || it > MAX_READY_MINUTES) return "Getting ready has to be between 0 and $MAX_READY_MINUTES minutes." }
    if (latestBedtime != null && parseTime(latestBedtime) == null) return LATEST_HINT
    if ((routineSteps?.size ?: 0) > MAX_ROUTINE_STEPS) return "Keep the routine to $MAX_ROUTINE_STEPS steps or fewer."
    if ((cleanName(eveningStepName)?.length ?: 0) > MAX_STEP_NAME || (cleanName(windDownStepName)?.length ?: 0) > MAX_STEP_NAME) {
      return "Keep each wind-down step's name to $MAX_STEP_NAME characters or fewer."
    }
    return null
  }

  /** The PC's JSON, property for property. */
  fun serialize(): String {
    val o =
      JsonObject(
        linkedMapOf(
          "SleepHours" to (sleepHours?.let { number(it) } ?: JsonNull),
          "ReadyMinutes" to (readyMinutes?.let { JsonPrimitive(it) } ?: JsonNull),
          "LatestBedtime" to (latestBedtime?.let { JsonPrimitive(it) } ?: JsonNull),
          "EveningStep" to (eveningStep?.let { JsonPrimitive(it) } ?: JsonNull),
          "WindDownStep" to (windDownStep?.let { JsonPrimitive(it) } ?: JsonNull),
          "RoutineSteps" to (routineSteps?.let { steps -> JsonArray(steps.map { JsonPrimitive(it) }) } ?: JsonNull),
          "QuietAfterWrapUp" to (quietAfterWrapUp?.let { JsonPrimitive(it) } ?: JsonNull),
          "LateCheckIns" to (lateCheckIns?.let { JsonPrimitive(it) } ?: JsonNull),
          "EveningStepName" to (eveningStepName?.let { JsonPrimitive(it) } ?: JsonNull),
          "WindDownStepName" to (windDownStepName?.let { JsonPrimitive(it) } ?: JsonNull),
        )
      )
    return o.toString()
  }

  companion object {
    /**
     * Hours of sleep as typed: "8", "7.5", or "7,5" from a number pad whose decimal key is a comma. Null when it
     * isn't a number.
     */
    fun typedHours(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    const val MIN_SLEEP_HOURS = 5.0
    const val MAX_SLEEP_HOURS = 12.0
    const val MAX_READY_MINUTES = 240
    const val MAX_ROUTINE_STEPS = 10
    const val MAX_STEP_NAME = 40
    const val KEY = "bedtime_choices"
    const val LATEST_HINT = "Try a latest bedtime like 1:00 AM."

    private val DEFAULTS = BedtimeSettings()
    private val HH_MM = Regex("^\\d{2}:\\d{2}$")

    val NONE = BedtimeChoices()

    /** Anything unreadable counts as no choices, so a bad value can't stop bedtime working. */
    fun parse(json: String?): BedtimeChoices {
      if (json.isNullOrBlank()) return NONE
      val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return NONE
      return runCatching {
          BedtimeChoices(
            sleepHours = o.prim("SleepHours")?.let { it.doubleOrNull ?: error("not a number") },
            readyMinutes = o.prim("ReadyMinutes")?.let { it.intOrNull ?: error("not a whole number") },
            latestBedtime = o.text("LatestBedtime"),
            eveningStep = o.prim("EveningStep")?.let { it.booleanOrNull ?: error("not true or false") },
            windDownStep = o.prim("WindDownStep")?.let { it.booleanOrNull ?: error("not true or false") },
            routineSteps = (o["RoutineSteps"] as? JsonArray)?.map { it.jsonPrimitive.content },
            quietAfterWrapUp = o.prim("QuietAfterWrapUp")?.let { it.booleanOrNull ?: error("not true or false") },
            lateCheckIns = o.prim("LateCheckIns")?.let { it.booleanOrNull ?: error("not true or false") },
            eveningStepName = o.text("EveningStepName"),
            windDownStepName = o.text("WindDownStepName"),
          )
        }
        .getOrDefault(NONE)
    }

    /** Extra routine steps from typed lines, trimmed, with blanks and repeats dropped. */
    fun cleanSteps(lines: List<String>): List<String> {
      val out = ArrayList<String>()
      for (line in lines.map { it.trim() }.filter { it.isNotEmpty() }) if (out.none { it.equals(line, ignoreCase = true) }) out += line
      return out
    }

    /** A typed step name, trimmed, or null when it's blank so the base's name is kept. */
    fun cleanName(name: String?): String? = name?.trim()?.takeIf { it.isNotEmpty() }

    /** Stored as HH:mm so it reads back the same on any phone or PC. */
    fun formatTime(time: LocalTime): String = StoredForms.storeTime(time)!!

    fun parseTime(text: String?): LocalTime? {
      val t = text?.trim() ?: return null
      if (!HH_MM.matches(t)) return null
      return runCatching { StoredForms.readTime(t) }.getOrNull()
    }

    private fun number(value: Double): JsonPrimitive = if (value == floor(value) && !value.isInfinite()) JsonPrimitive(value.toLong()) else JsonPrimitive(value)

    private fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

    private fun JsonObject.text(key: String): String? = prim(key)?.takeIf { it.isString }?.content
  }
}
