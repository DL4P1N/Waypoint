package io.github.dl4p1n.waypoint

import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // The app is always dark, so the system bars always get light icons, whatever the phone's own theme.
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    val app = WaypointApp.of(this)
    takePairLink(intent)
    setContent {
      val accent by app.look.accent.collectAsStateWithLifecycle()
      WaypointTheme(accent) { Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MainNavigation() } }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    takePairLink(intent)
  }

  /** A waypoint://pair link from the camera app, taken only within 10 minutes of opening Pair with your PC. */
  private fun takePairLink(intent: Intent?) {
    val data = intent?.data ?: return
    if (data.scheme == "waypoint" && data.host == "pair") WaypointApp.of(this).takePairLink(data.toString(), System.currentTimeMillis())
  }

  /** Each time the app is opened, anything that came due while it couldn't run goes out, and the alarm is set again. */
  override fun onStart() {
    super.onStart()
    val app = WaypointApp.of(this)
    app.scope.launch {
      app.catchUp()
      // A paired phone syncs each time the app opens. An unpaired one does nothing.
      app.sync.syncNow()
    }
  }
}
