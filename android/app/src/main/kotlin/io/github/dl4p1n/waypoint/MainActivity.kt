package io.github.dl4p1n.waypoint

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.dl4p1n.waypoint.budget.BudgetSection
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import io.github.dl4p1n.waypoint.ui.theme.applyBackground
import kotlinx.coroutines.launch

/**
 * Whether a screen should do what its intent asks. One made again ([restored]) or brought back from Recents carries the
 * same intent, which was done already.
 */
fun freshStart(restored: Boolean, flags: Int): Boolean = !restored && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

/**
 * Whether Back from a screen opens the app's first page. A screen a notification opened with nothing of Waypoint's
 * under it ([taskRoot]) would leave for the launcher otherwise; one opened from a page goes back to that page.
 */
fun backOpensApp(taskRoot: Boolean): Boolean = taskRoot

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    // The system bars' icons follow the picked background, not the phone's own theme: light on a dark page, dark on
    // Light and Sepia. The window is the page's colour from the first frame.
    val app = WaypointApp.of(this)
    applyBackground(app.look.background.value)
    if (freshStart(savedInstanceState != null, intent.flags)) {
      takePairLink(intent)
      takeBudget(intent)
    }
    setContent {
      WaypointTheme(app.look) { Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MainNavigation() } }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    takePairLink(intent)
    takeBudget(intent)
  }

  /**
   * A waypoint://pair link from the camera app, taken only within 10 minutes of opening Pair with your PC. It's taken
   * once: the intent is marked, so nothing reads it again. It's marked rather than having its link taken out, so it
   * still matches the intent the activity was started with (which the system and tests go by).
   */
  private fun takePairLink(intent: Intent?) {
    val data = intent?.data ?: return
    if (data.scheme != "waypoint" || data.host != "pair" || intent.getBooleanExtra(PAIR_LINK_TAKEN, false)) return
    intent.putExtra(PAIR_LINK_TAKEN, true)
    WaypointApp.of(this).takePairLink(data.toString(), System.currentTimeMillis())
  }

  /** A tapped budget notification opens Budget at what it's about. */
  private fun takeBudget(intent: Intent?) {
    val name = intent?.getStringExtra(BUDGET_SECTION) ?: return
    WaypointApp.of(this).openBudget.value = BudgetSection.entries.firstOrNull { it.name == name } ?: BudgetSection.Overview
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

  companion object {
    private const val PAIR_LINK_TAKEN = "io.github.dl4p1n.waypoint.pair_link_taken"
    private const val BUDGET_SECTION = "io.github.dl4p1n.waypoint.budget_section"

    /** Opens Budget at [section], a BudgetSection's name. */
    fun budgetIntent(context: Context, section: String?): Intent =
      Intent(context, MainActivity::class.java).putExtra(BUDGET_SECTION, section ?: BudgetSection.Overview.name)
  }
}
