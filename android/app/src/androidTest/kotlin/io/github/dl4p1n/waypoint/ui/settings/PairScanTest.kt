package io.github.dl4p1n.waypoint.ui.settings

import android.Manifest
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.camera.core.SurfaceRequest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The scan page, and asking for the camera: only when Scan the code is tapped, and what a refusal says. */
@RunWith(AndroidJUnit4::class)
class PairScanTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var granted by mutableStateOf(false)
  private var mayAsk = true
  private var asked = 0
  private var allowed = 0
  private var refused = 0
  private var settings = 0

  private fun access(grant: Boolean) {
    val registry =
      object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
          asked++
          assertEquals(Manifest.permission.CAMERA, input)
          granted = grant
          dispatchResult(requestCode, grant)
        }
      }
    val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
        WaypointTheme {
          val camera = rememberCameraAccess({ allowed++ }, { refused++ }, isGranted = { granted }, canAskAgain = { mayAsk })
          Column {
            CameraRefusedNote(camera.refusal) { settings++ }
            PrimaryButton(SyncWords.SCAN, camera.ask)
          }
        }
      }
    }
  }

  private fun scan() {
    compose.onNodeWithText(SyncWords.SCAN).performClick()
    compose.waitForIdle()
  }

  @Test
  fun it_asks_only_when_scanning_and_only_until_its_allowed() {
    access(grant = true)
    compose.waitForIdle()
    assertEquals(0, asked)
    scan()
    scan()
    assertEquals(listOf(1, 2, 0), listOf(asked, allowed, refused))
    compose.onNodeWithTag(ScanTags.REFUSED).assertDoesNotExist()
  }

  @Test
  fun a_refusal_says_so_and_scanning_asks_again() {
    access(grant = false)
    scan()
    compose.onNodeWithTag(ScanTags.REFUSED).assertTextEquals(ScanWords.REFUSED)
    compose.onNodeWithTag(ScanTags.OPEN_SETTINGS).assertDoesNotExist()
    scan()
    assertEquals(listOf(2, 0, 2), listOf(asked, allowed, refused))
  }

  @Test
  fun when_android_wont_ask_again_it_offers_settings() {
    mayAsk = false
    access(grant = false)
    // The first time may only be the prompt dismissed, which Android reports the same way, so scanning asks once more.
    scan()
    compose.onNodeWithTag(ScanTags.REFUSED).assertTextEquals(ScanWords.REFUSED)
    compose.onNodeWithTag(ScanTags.OPEN_SETTINGS).assertDoesNotExist()
    scan()
    compose.onNodeWithTag(ScanTags.REFUSED).assertTextEquals(ScanWords.BLOCKED)
    compose.onNodeWithTag(ScanTags.OPEN_SETTINGS).performClick()
    assertEquals(1, settings)

    // Allowed there, the note is gone on the way back.
    granted = true
    compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(ScanTags.REFUSED)).fetchSemanticsNodes().isEmpty() }
  }

  private fun page(width: Int, height: Int, fontScale: Float, note: () -> String?, onCancel: () -> Unit = {}) =
    compose.setContent {
      // Drawn at a set size, whatever the test phone's is.
      val density = LocalDensity.current.density.coerceAtMost(1f)
      CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
        WaypointTheme { Box(Modifier.requiredSize(width.dp, height.dp).testTag("page")) { PairScanContent(note(), onCancel) {} } }
      }
    }

  @Test
  fun it_says_where_the_code_is_and_what_was_wrong_with_another() {
    var note by mutableStateOf<String?>(null)
    var cancelled = 0
    page(360, 640, 1f, { note }, { cancelled++ })
    compose.onNodeWithText("Point the camera at the code on your PC. It's in Settings, then Sync, under Pair a phone.").assertExists()
    compose.onNodeWithContentDescription("Camera view").assertExists()
    compose.onNodeWithTag(ScanTags.NOTE).assertDoesNotExist()
    note = SyncWords.NOT_A_CODE
    compose.onNodeWithTag(ScanTags.NOTE).assertTextEquals(SyncWords.NOT_A_CODE)
    compose.onNodeWithTag(ScanTags.CANCEL).performClick()
    assertEquals(1, cancelled)
  }

  private fun fits() {
    val page = compose.onNodeWithTag("page").getUnclippedBoundsInRoot()
    val cancel = compose.onNodeWithTag(ScanTags.CANCEL).assertHeightIsAtLeast(44.dp).getUnclippedBoundsInRoot()
    val camera = compose.onNodeWithTag(ScanTags.CAMERA).assertHeightIsAtLeast(120.dp).getUnclippedBoundsInRoot()
    assertTrue("$cancel in $page", cancel.bottom <= page.bottom && cancel.right <= page.right)
    assertTrue("$camera in $page", camera.bottom <= page.bottom && camera.right <= page.right)
  }

  @Test
  fun large_text_leaves_the_camera_and_cancel_on_screen() {
    page(360, 560, 2f, { SyncWords.NOT_A_CODE })
    fits()
  }

  @Test
  fun on_its_side_the_camera_sits_beside_the_words() {
    page(720, 260, 2f, { SyncWords.NOT_A_CODE })
    fits()
    val camera = compose.onNodeWithTag(ScanTags.CAMERA).getUnclippedBoundsInRoot()
    assertTrue(compose.onNodeWithTag(ScanTags.CANCEL).getUnclippedBoundsInRoot().left >= camera.right)
  }
}

/** The real camera, allowed up front: it starts, shows a picture, and stops when told, more than once. */
@RunWith(AndroidJUnit4::class)
class PairCameraOnDeviceTest {
  @get:Rule val grant: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)

  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun it_starts_and_stops_and_starts_again() {
    assumeTrue(hasCamera(ApplicationProvider.getApplicationContext<Context>()))
    var on by mutableStateOf(false)
    var picture: SurfaceRequest? = null
    var trouble: String? = null
    compose.setContent {
      picture = rememberPairCamera(on, onText = {}, onTrouble = { trouble = it }, onNoCamera = { trouble = "no camera" })
      WaypointTheme { CameraPicture(picture) }
    }
    compose.waitForIdle()
    assertEquals(null, picture)
    repeat(3) {
      on = true
      compose.waitUntil(20_000) { picture != null }
      on = false
      compose.waitUntil(5_000) { picture == null }
    }
    assertEquals(null, trouble)
  }
}
