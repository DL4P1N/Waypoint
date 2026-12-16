package io.github.dl4p1n.waypoint.look

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.testing.RepoFiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The synced preferences as a map, as the phone's preferences table holds them. */
class MapSyncedPrefs(vararg start: Pair<String, String>) : SyncedPrefs {
  val values = MutableStateFlow(mapOf(*start))

  override suspend fun get(key: String): String? = values.value[key]

  override suspend fun set(key: String, value: String) {
    values.value += key to value
  }

  override fun observe(key: String): Flow<String?> = values.map { it[key] }
}

class LookSyncTest {
  @Test
  fun the_keys_are_the_pcs_and_synced_in_the_schema() {
    assertEquals("theme", LookSync.ACCENT)
    assertEquals("theme_background", LookSync.BACKGROUND)
    val schema = Json.parseToJsonElement(RepoFiles.text("sync/schema.json")).jsonObject
    val preferences = schema.getValue("tables").jsonArray.single { it.jsonObject["name"]?.jsonPrimitive?.content == "preferences" }.jsonObject
    val only = preferences.getValue("only_keys").jsonArray.map { it.jsonPrimitive.content }
    assertTrue(LookSync.ACCENT in only && LookSync.BACKGROUND in only, "only_keys is $only")
    assertTrue(LookSync.KEYS.none { it in preferences.getValue("never_keys").jsonObject }, "A look key is in never_keys")
  }

  @Test
  fun a_phones_old_picks_are_copied_across_once() = runBlocking {
    val local = MemoryKeyValues().apply {
      putString("look_background", "sepia")
      putString("theme", "amber")
    }
    val synced = MapSyncedPrefs()
    LookSync(local, synced).moveOnce()
    assertEquals(mapOf("theme" to "amber", "theme_background" to "sepia"), synced.values.value)
    assertEquals(true, local.getBoolean(LookSync.MOVED))

    // Done once: a later change to the synced rows isn't undone by the old copy.
    synced.set("theme", "teal")
    LookSync(local, synced).moveOnce()
    assertEquals("teal", synced.values.value["theme"])
  }

  @Test
  fun a_look_already_synced_wins_over_the_old_copy() = runBlocking {
    val local = MemoryKeyValues().apply { putString("look_background", "light") }
    val synced = MapSyncedPrefs("theme_background" to "midnight")
    val changes = mutableListOf<Pair<String, String>>()
    val job = launch { LookSync(local, synced).follow { key, value -> changes += key to value } }
    settle()
    assertEquals("midnight", synced.values.value["theme_background"])
    assertEquals("midnight", local.getString("look_background"))
    assertEquals(listOf("theme_background" to "midnight"), changes)
    job.cancel()
  }

  @Test
  fun nothing_picked_copies_nothing() = runBlocking {
    val synced = MapSyncedPrefs()
    LookSync(MemoryKeyValues(), synced).moveOnce()
    assertEquals(emptyMap(), synced.values.value)
  }

  @Test
  fun a_pick_from_another_device_is_kept_and_told() = runBlocking {
    val local = MemoryKeyValues().apply { putString("theme", "gray") }
    val synced = MapSyncedPrefs("theme" to "gray")
    val changes = mutableListOf<Pair<String, String>>()
    val look = LookSync(local, synced)
    val job = launch { look.follow { key, value -> changes += key to value } }
    settle()
    assertEquals(emptyList(), changes)

    synced.set("theme", "mono")
    synced.set("theme_background", "graphite")
    settle()
    assertEquals(setOf("theme" to "mono", "theme_background" to "graphite"), changes.toSet())
    assertEquals("mono", look.saved("theme"))
    assertEquals("graphite", local.getString("look_background"))

    // A pick here goes to the synced rows and isn't told back.
    local.putString("theme", "blue")
    look.send("theme", "blue")
    settle()
    assertEquals("blue", synced.values.value["theme"])
    assertEquals(2, changes.size)
    job.cancel()
  }

  @Test
  fun the_local_keys_are_where_the_phones_kept_them() {
    assertEquals("theme", LookSync.localKey(LookSync.ACCENT))
    assertEquals("look_background", LookSync.localKey(LookSync.BACKGROUND))
    assertNull(LookSync(MemoryKeyValues(), MapSyncedPrefs()).saved(LookSync.BACKGROUND))
  }

  /** Lets the launched follower take what has changed. */
  private suspend fun settle() = repeat(20) { yield() }
}
