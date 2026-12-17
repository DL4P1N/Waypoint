package io.github.dl4p1n.waypoint.screenshots

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.dl4p1n.waypoint.MainNavigation
import io.github.dl4p1n.waypoint.NavTags
import io.github.dl4p1n.waypoint.Tab
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Takes the README's Android screenshots from the made-up demo data (the debug SeedReceiver's "demo" mode), with the
 * bottom bar at rest (its label has faded). It does nothing unless run with `-e screenshots true`, so ordinary
 * connected test runs don't touch the database or take pictures; scripts/screenshots-android.ps1 runs it and pulls
 * the files. The PNGs land in the app's external files folder under screenshots/.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val out = File(context.getExternalFilesDir(null), "screenshots")

  @Before
  fun only_when_asked() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
  }

  private fun seedDemo() {
    val done = CountDownLatch(1)
    val intent = Intent().setComponent(ComponentName(context, "io.github.dl4p1n.waypoint.debug.SeedReceiver")).putExtra("mode", "demo")
    context.sendOrderedBroadcast(intent, null, object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) = done.countDown()
    }, null, 0, null, null)
    check(done.await(60, TimeUnit.SECONDS)) { "The demo data was not seeded" }
  }

  /** Lets the bar's label fade (it holds for under two seconds), then a real-time pause for the frame to reach the screen. */
  private fun settle() {
    compose.mainClock.advanceTimeBy(3_000)
    compose.waitForIdle()
    Thread.sleep(600)
  }

  private fun shot(name: String, width: Int? = null) {
    // A demo reminder that has come due would show as a banner over the page.
    (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancelAll()
    Thread.sleep(500)
    val full = instrumentation.uiAutomation.takeScreenshot()
    val bitmap = if (width == null) full else Bitmap.createScaledBitmap(full, width, full.height * width / full.width, true)
    out.mkdirs()
    File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private fun open(tab: Tab) {
    compose.onNodeWithTag(NavTags.tab(tab)).performClick()
    settle()
  }

  @Test
  fun take_the_readme_screenshots() {
    val app = WaypointApp.of(context)
    // So To do doesn't show its ask about notifications.
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
    // Nor its ask about exact alarms.
    instrumentation.uiAutomation.executeShellCommand("appops set ${context.packageName} SCHEDULE_EXACT_ALARM allow").close()
    seedDemo()
    out.deleteRecursively()
    try {
      compose.setContent {
        WaypointTheme(app.look) { Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MainNavigation() } }
      }
      settle()
      shot("android-home", 400)
      open(Tab.Todo)
      shot("android-todo", 400)
      open(Tab.Week)
      shot("android-week", 400)
      open(Tab.Budget)
      shot("android-budget", 400)
      open(Tab.Home)

      // Mid-drag: a finger on the bar between To do and Week, held there while the picture is taken.
      compose.onNodeWithTag(NavTags.BAR_TRACK).performTouchInput {
        down(Offset(width * 0.1f, centerY))
        for (step in 1..7) moveTo(Offset(width * (0.1f + 0.04f * step), centerY))
      }
      compose.mainClock.advanceTimeBy(300)
      compose.waitForIdle()
      Thread.sleep(600)
      shot("android-bar-mid-drag", 400)
      compose.onNodeWithTag(NavTags.BAR_TRACK).performTouchInput { up() }
      open(Tab.Home)

      app.look.setBackground(Backgrounds.Light)
      settle()
      shot("android-home-light", 400)
      app.look.setBackground(Backgrounds.Sepia)
      settle()
      shot("android-home-sepia", 400)
    } finally {
      app.look.setBackground(Backgrounds.Black)
    }
  }
}
