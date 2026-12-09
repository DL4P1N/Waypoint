package io.github.dl4p1n.waypoint.ui.settings

import android.Manifest
import android.content.Context
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.sync.PairState
import io.github.dl4p1n.waypoint.sync.PairStep
import io.github.dl4p1n.waypoint.sync.SyncStatus
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.ZoneOffset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A system prompt that answers at once, and counts how often it was asked. */
private class Answering(private val grant: Boolean, private val onAnswer: (Boolean) -> Unit) : ActivityResultRegistry() {
  var asked = 0

  override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
    asked++
    onAnswer(grant)
    dispatchResult(requestCode, grant)
  }
}

/** The Nearby devices explanation, the answer to it, and that nothing asks before pairing starts. */
@RunWith(AndroidJUnit4::class)
class NearbyAccessTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app get() = WaypointApp.of(ApplicationProvider.getApplicationContext<Context>())
  private var granted = false

  @Before fun reset() { app.settings.nearbyDenied = false }

  @After fun tidy() { app.settings.nearbyDenied = false }

  private fun answering(grant: Boolean) = Answering(grant) { if (it) granted = true }

  private fun content(registry: ActivityResultRegistry, body: @Composable (NearbyAccess) -> Unit) {
    val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
        WaypointTheme { body(rememberNearbyAccess { granted }) }
      }
    }
  }

  private fun pairing(registry: ActivityResultRegistry) =
    content(registry) { n ->
      SyncPairContent(PairStep.Start(), {}, {}, {}, {}, {}, {}, {})
      NearbyNote(n.state, n.allow, n.openSettings)
    }

  private fun paired(problem: String?) = SyncStatus(PairState.PAIRED, "Desk PC", null, false, problem, null)

  @Test
  fun pairing_explains_before_it_asks() {
    val registry = answering(grant = true)
    pairing(registry)
    compose.onNodeWithTag(NearbyTags.NOTE).assertExists()
    assertEquals("To find and reach your PC on your Wi-Fi, Waypoint needs to see nearby devices. It doesn't use your location.", NearbyWords.ASK)
    assertEquals(0, registry.asked)
  }

  @Test
  fun allowing_asks_once_and_the_note_goes() {
    val registry = answering(grant = true)
    pairing(registry)
    compose.onNodeWithTag(NearbyTags.ALLOW).performClick()
    compose.waitForIdle()
    assertEquals(1, registry.asked)
    compose.onNodeWithTag(NearbyTags.NOTE).assertDoesNotExist()
    assertFalse(app.settings.nearbyDenied)
  }

  @Test
  fun refusing_says_so_and_offers_settings() {
    val registry = answering(grant = false)
    pairing(registry)
    compose.onNodeWithTag(NearbyTags.ALLOW).performClick()
    compose.waitForIdle()
    assertEquals(1, registry.asked)
    compose.onNodeWithTag(NearbyTags.NOTE).assertExists()
    compose.onNodeWithTag(NearbyTags.OPEN_SETTINGS).assertExists()
    compose.onNodeWithTag(NearbyTags.ALLOW).assertDoesNotExist()
    assertTrue(app.settings.nearbyDenied)
    // Pairing by code is still there.
    compose.onNodeWithTag(SyncPairTags.SCAN).assertExists()
    compose.onNodeWithTag(SyncPairTags.TYPE).assertExists()
  }

  @Test
  fun a_refusal_is_remembered_so_the_next_note_goes_to_settings() {
    app.settings.nearbyDenied = true
    val registry = answering(grant = true)
    pairing(registry)
    compose.onNodeWithTag(NearbyTags.OPEN_SETTINGS).assertExists()
    compose.onNodeWithTag(NearbyTags.ALLOW).assertDoesNotExist()
    assertEquals(0, registry.asked)
  }

  @Test
  fun the_settings_button_opens_this_apps_page() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val intent = appSettingsIntent(context)
    assertEquals(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
    assertEquals("package:${context.packageName}", intent.data.toString())
  }

  @Test
  fun the_sync_section_shows_it_when_the_pc_cant_be_reached() {
    val registry = answering(grant = false)
    content(registry) { n -> SyncSectionContent(paired("not_near"), ZoneOffset.UTC, {}, {}, n.state, n.allow, n.openSettings) }
    compose.onNodeWithTag(NearbyTags.NOTE).assertExists()
    compose.onNodeWithTag(NearbyTags.ALLOW).performClick()
    compose.waitForIdle()
    compose.onNodeWithTag(NearbyTags.OPEN_SETTINGS).assertExists()
    assertEquals(1, registry.asked)
  }

  @Test
  fun a_paired_phone_that_synced_is_not_nagged() {
    val registry = answering(grant = true)
    content(registry) { n -> SyncSectionContent(paired(null), ZoneOffset.UTC, {}, {}, n.state, n.allow, n.openSettings) }
    compose.onNodeWithTag(NearbyTags.NOTE).assertDoesNotExist()
    assertEquals(0, registry.asked)
  }

  @Test
  fun nothing_asks_while_unpaired() {
    val registry = answering(grant = true)
    content(registry) { n ->
      SyncSectionContent(SyncStatus(PairState.UNPAIRED, null, null, false, null, null), ZoneOffset.UTC, {}, {}, n.state, n.allow, n.openSettings)
    }
    compose.onNodeWithTag(NearbyTags.NOTE).assertDoesNotExist()
    compose.onNodeWithTag(NearbyTags.ALLOW).assertDoesNotExist()
    assertEquals(0, registry.asked)
  }

  @Test
  fun the_real_check_matches_the_permission() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val real = context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == android.content.pm.PackageManager.PERMISSION_GRANTED
    assertEquals(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || real, nearbyGranted(context))
  }
}

/** With the permission given up front, the real check says so and the note stays away. */
@RunWith(AndroidJUnit4::class)
class NearbyGrantedTest {
  @get:Rule val grant: GrantPermissionRule =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GrantPermissionRule.grant(Manifest.permission.NEARBY_WIFI_DEVICES) else GrantPermissionRule.grant()

  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun granted_shows_no_note() {
    assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    compose.setContent {
      WaypointTheme {
        val n = rememberNearbyAccess()
        SyncSectionContent(SyncStatus(PairState.PAIRED, "Desk PC", null, false, "not_near", null), ZoneOffset.UTC, {}, {}, n.state, n.allow, n.openSettings)
        assertEquals(NearbyState.Granted, n.state)
        assertTrue(nearbyGranted(LocalContext.current))
      }
    }
    compose.onNodeWithTag(NearbyTags.NOTE).assertDoesNotExist()
  }
}

/** Opening the app asks for nothing: the system permission screen would take the front. */
@RunWith(AndroidJUnit4::class)
class NearbyAtStartTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  @Test
  fun opening_the_app_shows_no_permission_prompt() {
    compose.waitForIdle()
    Thread.sleep(1_500)
    val shell = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys window")
    val windows = java.io.FileInputStream(shell.fileDescriptor).bufferedReader().use { it.readText() }
    val focus = windows.lines().firstOrNull { it.contains("mCurrentFocus") }.orEmpty()
    assertTrue("no front window found", focus.isNotBlank())
    assertFalse("front window: $focus", focus.contains("permissioncontroller") || focus.contains("GrantPermissions"))
  }
}
