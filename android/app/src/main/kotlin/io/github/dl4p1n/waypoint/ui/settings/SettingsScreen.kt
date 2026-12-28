package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import io.github.dl4p1n.waypoint.ui.common.PageMargins
import io.github.dl4p1n.waypoint.ui.common.PageScaffold
import io.github.dl4p1n.waypoint.ui.setup.NotificationsOffSection

object SettingsTags {
  const val LIST = "settings-list"
}

/**
 * The PC's Settings sections that have a place on the phone, in the PC's order, with About last. Each section is its
 * own file in this package, so several people can add rows at once without touching each other's work. Backup sits
 * before About: the PC has Back up now and Restore in its tray menu, and the phone has no tray. The PC's
 * Notes folder, Discord and Connections sections aren't here: the phone keeps notes inside the app. Sync with your
 * PC sits before Backup; it only talks to the PC the user pairs. Over them all, while notifications are off, a line
 * says so.
 */
private val sections: List<@Composable () -> Unit> =
  listOf(
    { NotificationsOffSection() },
    { LookSection() },
    { WorkSection() },
    { ScheduleSection() },
    { BedtimeSection() },
    { SummariesSection() },
    { BudgetSection() },
    { FeedbackSection() },
    { SyncSection() },
    { BackupSection() },
    { AboutSection() },
  )

@Composable
fun SettingsScreen() {
  PageScaffold(title = "Settings") { padding ->
    Column(
      Modifier.fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(start = PageMargins.Start, end = PageMargins.End, bottom = 28.dp)
        .testTag(SettingsTags.LIST)
    ) {
      sections.forEach { it() }
    }
  }
}

/** Screens that open over Settings. Register each with entry<YourKey> { ... } here, with its key in this package. */
fun EntryProviderScope<NavKey>.settingsEntries() {
  entry<SyncPair> { SyncPairScreen() }
  entry<ScheduleEntryKey> { ScheduleEntryScreen(it) }
}
