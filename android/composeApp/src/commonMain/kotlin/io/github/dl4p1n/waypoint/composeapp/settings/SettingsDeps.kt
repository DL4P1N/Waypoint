package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.dl4p1n.waypoint.calendar.LeaveSettings
import io.github.dl4p1n.waypoint.calendar.ScheduleStore
import io.github.dl4p1n.waypoint.composeapp.theme.LookChoice
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.sync.engine.PairFlow
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Why the camera can't scan: there's none (the simulator), or Waypoint isn't allowed to use it. */
enum class ScanProblem {
  NoCamera,
  NotAllowed,
}

/**
 * A live camera view that reads the first QR code it sees: [onRead] gets its text once, [onCannot] says why it can't
 * scan at all. The iPhone's is AVFoundation's, in a UIKit view (iosMain's QrScannerView).
 */
typealias QrScanner = @Composable (onRead: (String) -> Unit, onCannot: (ScanProblem) -> Unit, modifier: Modifier) -> Unit

/**
 * What Settings needs from PC sync. The engine and the pairing steps are made the first time they're asked for, so a
 * launch that never opens Settings or syncs never reads the sync files. [scope] lasts as long as the app, so Sync now
 * and Stop syncing finish even if the page is left. [scanner] is the camera, or null where there's none to offer.
 * [askForLocalNetwork] runs when Pair with your PC opens, so the iPhone asks about Local Network before any connection.
 */
class SyncAccess(
  val engine: () -> SyncEngine,
  val pairFlow: () -> PairFlow,
  val scope: CoroutineScope,
  val scanner: QrScanner?,
  val askForLocalNetwork: () -> Unit = {},
)

/**
 * Everything the Settings page reads and changes: the [look] (background and accent), sync, the evening's work hours
 * and summaries (the shared [EveningStore], on the same database), Backup ([backup], none where it can't be offered), and the app's [version]. [afterEveningChange] runs after work hours or a
 * summary switch change, so the notifications planned from them can be made again. [startPairing] opens Pair with
 * your PC the first time Settings shows (a test launch's screenshot). [leave] is Time to leave's minutes to get there for
 * each calendar and regular class, which the notifications follow as soon as they're saved. [calendars] is Calendar
 * links: the links this phone reads itself, and each calendar's options.
 */
class SettingsDeps(
  val sync: SyncAccess,
  val evening: EveningStore,
  val version: String,
  val afterEveningChange: suspend () -> Unit = {},
  startPairing: Boolean = false,
  val look: LookChoice? = null,
  val leave: LeaveSettings? = null,
  val schedule: ScheduleStore? = null,
  val backup: BackupAccess? = null,
  val calendars: CalendarAccess? = null,
) {
  private var pairAskedFor = startPairing

  /** Whether to open on Pair with your PC: true once, if a test launch asked for it. */
  fun takeStartPairing(): Boolean = pairAskedFor.also { pairAskedFor = false }

  private val dayLooks = MutableStateFlow(0)

  /** Counts up each time the app looks at the date again, for the page while it's open. */
  val dayChecks: StateFlow<Int> = dayLooks.asStateFlow()

  /** The day a new shift goes on looks at today again: the app is back at the front, or open past midnight. */
  fun checkDay() {
    dayLooks.update { it + 1 }
  }
}
