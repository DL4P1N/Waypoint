package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.WireError
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Single values between the wire and the phone's database, typed by sync/schema.json. Flags are 0 or 1 in the
 * database, JSON columns are text, and History reminders are lines. Dates and times are read strictly, to the letter
 * of their pattern, as java.time's STRICT resolver read them on Android.
 */
object WireValues {
  private val DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")
  private val TIME = Regex("""^\d{2}:\d{2}$""")
  private val MOMENT = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$""")
  private val INSTANT = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$""")
  private val UUID_ANY_CASE = Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")
  private val SPACES = Regex("""\s+""")

  /** The database value for a wire value, or a [WireError] when the type doesn't allow it. */
  fun toDb(type: String, wire: JsonElement?): Any? {
    if (wire == null || wire is JsonNull) return null
    return when (type) {
      "bool" -> (wire as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull?.let { if (it) 1L else 0L } ?: throw WireError("Not a flag: $wire")
      "int" -> (wire as? JsonPrimitive)?.takeIf { !it.isString && !it.content.contains('.') && !it.content.contains('e', true) }?.longOrNull ?: throw WireError("Not a whole number: $wire")
      "json" -> SyncJson.json.encodeToString(JsonElement.serializer(), wire)
      else -> {
        val text = (wire as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw WireError("Not text: $wire")
        check(type, text)
        text
      }
    }
  }

  /** The wire value for a database value. */
  fun toWire(type: String, db: Any?): JsonElement {
    if (db == null) return JsonNull
    return when (type) {
      "bool" -> JsonPrimitive(asLong(db) != 0L)
      "int" -> JsonPrimitive(asLong(db))
      "json" -> Json.parseToJsonElement(db.toString())
      else -> JsonPrimitive(db.toString())
    }
  }

  private fun asLong(db: Any): Long = (db as? Number)?.toLong() ?: (db as? Boolean)?.let { if (it) 1L else 0L } ?: db.toString().toLong()

  private fun check(type: String, text: String) {
    val ok =
      when (type) {
        "date" -> DATE.matches(text) && parses { LocalDate.parse(text) }
        "time" -> TIME.matches(text) && parses { LocalTime.parse(text) }
        "moment" -> MOMENT.matches(text) && parses { LocalDateTime.parse(text) }
        "instant" -> INSTANT.matches(text) && parses { Instant.parse(text) }
        "uid" -> text.isNotEmpty() && !(UUID_ANY_CASE.matches(text) && text != text.lowercase())
        else -> true
      }
    if (!ok) throw WireError("Not a $type: $text")
  }

  private inline fun parses(block: () -> Any): Boolean = runCatching(block).isSuccess

  /** A UTC instant on the wire, as local wall time in [zone] (notes.created_at), to the second. */
  fun instantToLocal(wire: String, zone: TimeZone): String = moment(Instant.parse(wire).toLocalDateTime(zone))

  /** Local wall time in [zone] as the wire's UTC instant, with three fraction digits. */
  fun localToInstant(local: String, zone: TimeZone): String = instantOf(LocalDateTime.parse(local).toInstant(zone).toEpochMilliseconds())

  /** A UTC instant from epoch ms, as the wire writes it: always three fraction digits. */
  fun instantOf(ms: Long): String {
    val at = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC)
    val millis = ((ms % 1000) + 1000) % 1000
    return moment(at) + "." + millis.toString().padStart(3, '0') + "Z"
  }

  /** uuuu-MM-ddTHH:mm:ss, the seconds always written and any fraction left off. */
  private fun moment(at: LocalDateTime): String =
    at.year.toString().padStart(4, '0') + "-" + two(at.month.number) + "-" + two(at.day) + "T" + two(at.hour) + ":" + two(at.minute) + ":" + two(at.second)

  private fun two(n: Int) = n.toString().padStart(2, '0')

  /**
   * History reminders as the phone keeps them, one line each: the moment, then a tab and the message when there is
   * one, with whitespace inside a message kept as one space. An empty list is null.
   */
  fun historyRemindersToDb(wire: JsonElement?): String? {
    if (wire == null || wire is JsonNull) return null
    val list = wire as? JsonArray ?: throw WireError("Not a list: $wire")
    if (list.isEmpty()) return null
    return list.joinToString("\n") { element ->
      val o = element.jsonObject
      val at = o["at"]?.jsonPrimitive?.content ?: throw WireError("A reminder with no time")
      check("moment", at)
      val message = (o["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
      at + (message?.let { "\t" + it.replace(SPACES, " ") } ?: "")
    }
  }

  fun historyRemindersToWire(db: String?): JsonElement {
    val lines = db.orEmpty().lines().filter { it.isNotBlank() }
    if (lines.isEmpty()) return JsonNull
    return JsonArray(
      lines.map { line ->
        val parts = line.split('\t', limit = 2)
        buildJsonObject {
          put("at", parts[0])
          put("message", parts.getOrNull(1))
        }
      }
    )
  }

  /** A reminder list sorted as the wire wants it: by at, then message (null first), then follow_up (false first). */
  fun sortReminders(list: List<JsonObject>): JsonArray =
    JsonArray(
      list.sortedWith(
        compareBy<JsonObject>({ it["at"]?.jsonPrimitive?.content }, { (it["message"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }, {
          it["follow_up"]?.jsonPrimitive?.booleanOrNull ?: false
        })
      )
    )
}
