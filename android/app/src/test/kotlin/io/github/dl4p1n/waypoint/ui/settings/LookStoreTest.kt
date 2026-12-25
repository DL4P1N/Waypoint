package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.look.SyncedPrefs
import io.github.dl4p1n.waypoint.look.TextSize
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

/** The look on Android: picks kept in SharedPreferences before it synced move into the synced preferences once. */
@OptIn(ExperimentalCoroutinesApi::class)
class LookStoreTest {
  private class Synced(vararg start: Pair<String, String>) : SyncedPrefs {
    val values = MutableStateFlow(mapOf(*start))

    override suspend fun get(key: String): String? = values.value[key]

    override suspend fun set(key: String, value: String) {
      values.value += key to value
    }

    override fun observe(key: String): Flow<String?> = values.map { it[key] }
  }

  private val scope = TestScope()

  @Test
  fun the_picks_kept_on_this_phone_move_into_the_synced_preferences() {
    val local = MemoryKeyValues().apply {
      putString("theme", "teal")
      putString("look_background", "midnight")
    }
    val synced = Synced()
    val look = LookStore(local, synced, scope)
    scope.runCurrent()

    assertEquals(mapOf("theme" to "teal", "theme_background" to "midnight"), synced.values.value)
    assertEquals(AccentTheme.Teal, look.accent.value)
    assertEquals(Backgrounds.Midnight, look.background.value)
    scope.cancel()
  }

  @Test
  fun the_move_happens_once_and_a_synced_look_wins() {
    val local = MemoryKeyValues().apply { putString("look_background", "light") }
    val synced = Synced("theme_background" to "sepia")
    val look = LookStore(local, synced, scope)
    // The app opens in the copy it kept, then takes the synced pick.
    assertEquals(Backgrounds.Light, look.background.value)
    scope.runCurrent()
    assertEquals(Backgrounds.Sepia, look.background.value)
    assertEquals("sepia", synced.values.value["theme_background"])
    assertEquals("sepia", local.getString("look_background"))

    // A later launch doesn't copy again, even if this phone's copy differs.
    local.putString("theme", "amber")
    LookStore(local, synced, scope)
    scope.runCurrent()
    assertEquals(null, synced.values.value["theme"])
    scope.cancel()
  }

  @Test
  fun a_pick_here_is_synced_and_one_from_the_pc_shows_at_once() {
    val local = MemoryKeyValues()
    val synced = Synced()
    val look = LookStore(local, synced, scope)
    scope.runCurrent()

    look.setAccent(AccentTheme.Mono)
    look.setBackground(Backgrounds.Graphite)
    scope.runCurrent()
    assertEquals(mapOf("theme" to "mono", "theme_background" to "graphite"), synced.values.value)

    // The PC's pick arrives through a sync.
    synced.values.value += "theme" to "blue"
    scope.runCurrent()
    assertEquals(AccentTheme.Blue, look.accent.value)
    assertEquals("blue", local.getString("theme"))
    scope.cancel()
  }

  @Test
  fun the_text_size_is_remembered_here_and_never_synced() {
    val local = MemoryKeyValues()
    val synced = Synced("text_size" to "small")
    val look = LookStore(local, synced, scope)
    scope.runCurrent()
    assertEquals(TextSize.Normal, look.textSize.value)

    look.setTextSize(TextSize.ExtraLarge)
    scope.runCurrent()
    assertEquals(TextSize.ExtraLarge, look.textSize.value)
    assertEquals(TextSize.ExtraLarge, LookStore(local).textSize.value)
    assertEquals(mapOf("text_size" to "small"), synced.values.value)

    local.putString("text_size", "enormous")
    assertEquals(TextSize.Normal, LookStore(local).textSize.value)
    scope.cancel()
  }

  @Test
  fun without_sync_picks_stay_on_the_phone() {
    val local = MemoryKeyValues()
    LookStore(local).setBackground(Backgrounds.Sepia)
    assertEquals(Backgrounds.Sepia, LookStore(local).background.value)
  }
}
