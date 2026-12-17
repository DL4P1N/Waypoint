package io.github.dl4p1n.waypoint.sync

import java.io.File
import java.net.JarURLConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One worked example from sync/vectors: which set and file it's in, its id inside the file, and its JSON. */
data class SyncVectorCase(val set: String, val file: String, val id: String, val json: JsonObject) {
  val name: String get() = json["name"]?.jsonPrimitive?.content ?: id

  override fun toString() = "$file $id $name"
}

/**
 * The sync contract shared with the PC (sync/ at the repo root), read straight from the repo: build.gradle.kts adds
 * that folder to the JVM tests' resources, so these are the very files the PC tests read, not a copy.
 */
object SyncFiles {
  /** Every set, as named in docs/design/sync-design.md 7.1, with the file or folder it lives in. */
  val sets: Map<String, String> =
    linkedMapOf(
      "hlc" to "vectors/hlc",
      "wire" to "vectors/wire",
      "merge" to "vectors/merge",
      "crypto" to "vectors/crypto.json",
      "qr" to "vectors/qr.json",
      "session" to "vectors/session",
    )

  // Values in a vector file that describe the file, not a case.
  private val notCases = setOf("about", "base", "zone", "kind", "now", "device", "maxBytes")

  fun text(path: String): String {
    val stream = SyncFiles::class.java.getResourceAsStream("/$path") ?: error("$path isn't in sync/")
    return stream.use { it.readBytes().toString(Charsets.UTF_8) }
  }

  fun load(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject

  val schema: JsonObject by lazy { load("schema.json") }

  /** Every .json file under a folder of sync/, relative to sync/, in a fixed order. */
  fun listJson(folder: String): List<String> {
    val url = SyncFiles::class.java.getResource("/$folder") ?: error("$folder isn't in sync/")
    val found =
      when (url.protocol) {
        "file" -> {
          val root = File(url.toURI())
          root.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.map { "$folder/" + it.relativeTo(root).invariantSeparatorsPath }.toList()
        }
        "jar" -> {
          val connection = url.openConnection() as JarURLConnection
          connection.jarFile.use { jar -> jar.entries().toList().map { it.name }.filter { it.startsWith("$folder/") && it.endsWith(".json") } }
        }
        else -> error("Can't list $url")
      }
    return found.sorted()
  }

  /** The files of a set, relative to sync/, in a fixed order. */
  fun files(set: String): List<String> {
    val place = sets.getValue(set)
    return if (place.endsWith(".json")) listOf(place) else listJson(place)
  }

  /**
   * Every case of a set. A case is each object in a list at the top of a file, or one level down (qr.json's typed),
   * or an object of plain values on its own (crypto.json's expect). The PC's SyncVectors reads them the same way.
   */
  fun cases(set: String): List<SyncVectorCase> = files(set).flatMap { file -> collect(set, file, "", load(file)) }

  private fun collect(set: String, file: String, prefix: String, json: JsonObject): List<SyncVectorCase> =
    json.entries.flatMap { (key, value) ->
      when {
        prefix.isEmpty() && key in notCases -> emptyList()
        value is JsonArray && value.isNotEmpty() && value.all { it is JsonObject } ->
          value.mapIndexed { i, item -> SyncVectorCase(set, file, "$prefix$key[$i]", item.jsonObject) }
        value is JsonObject && value.values.any { it is JsonArray } -> collect(set, file, "$prefix$key.", value)
        value is JsonObject -> listOf(SyncVectorCase(set, file, prefix + key, value))
        else -> emptyList()
      }
    }
}
