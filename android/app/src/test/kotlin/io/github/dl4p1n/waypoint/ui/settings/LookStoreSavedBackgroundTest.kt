package io.github.dl4p1n.waypoint.ui.settings

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Test
import org.junit.Assert.assertEquals

class LookStoreSavedBackgroundTest {
  private fun prefs(saved: String?): SharedPreferences =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
      if (method.name == "getString" && args[0] == "look_background") saved else null
    } as SharedPreferences

  @Test
  fun savedBackgroundIsReadSynchronously() {
    assertEquals("light", LookStore.savedBackground(prefs("light")).name)
    assertEquals("sepia", LookStore.savedBackground(prefs("sepia")).name)
  }

  @Test
  fun nothingSavedOrUnknownIsBlack() {
    assertEquals("black", LookStore.savedBackground(prefs(null)).name)
    assertEquals("black", LookStore.savedBackground(prefs("nonsense")).name)
  }
}
