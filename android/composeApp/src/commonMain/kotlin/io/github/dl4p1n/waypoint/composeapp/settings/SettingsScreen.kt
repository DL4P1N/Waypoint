package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.composeapp.resources.Res
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.CheckRow
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.Panel
import io.github.dl4p1n.waypoint.composeapp.ui.PanelLine
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.PrimaryButton
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.push
import io.github.dl4p1n.waypoint.evening.EveningStore
import io.github.dl4p1n.waypoint.evening.ShiftDay
import io.github.dl4p1n.waypoint.sync.engine.SyncWords
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.ExperimentalResourceApi

/** The PC's and Android's words for Settings' parts that the iPhone has too. */
object SettingsWords {
  const val TITLE = "Settings"
  const val SAVED_AS_YOU_GO = "Changes here are saved as soon as you make them."

  const val SUMMARIES = "Morning and Sunday summaries"
  const val MORNING = "Morning briefing at 7:30 AM: today's classes, what's scheduled and due today and tomorrow, safe to spend, and what your budget needs attention for"
  const val SUNDAY = "Sunday summary at 6:00 PM: the week ahead's exams and deadlines, what your budget needs attention for, and your spending review"
  const val SUMMARIES_NOTE = "Both are put together on this phone and come as notifications. These switches are this phone's own, so they never sync."

  const val BEDTIME = "Bedtime"
  const val BEDTIME_LINE = "Bedtime and wind-down"
  const val BEDTIME_DETAIL = "When to be in bed, the wind-down and its reminders are on the Bedtime page."

  const val ABOUT = "About"
  const val VERSION = "Version"
  const val FONT = "Font"
  const val FONT_LICENSE = "Selawik, under the SIL Open Font License 1.1"
  const val LICENSE_TITLE = "Selawik font license"
}

/**
 * Settings on the iPhone: Android's sections that have a place here, in Android's order. Look (the background and
 * accent, as on Android), Work hours (the shared
 * EveningStore, used by bedtime and pay straight away), Calendar links (the links this phone reads itself, with each
 * calendar's options, as Android's Settings, Schedule), Time to leave (minutes to get there for each calendar and
 * regular class, Android's per-calendar options), a link to Bedtime's own settings, the morning and Sunday
 * summaries (this phone's switches), Checking minimum and cushion, Sync with your PC, Backup (Android's file, so a backup moves between the phones),
 * and About. The regular schedule is here as on Android (ScheduleSection). Android's card sound and Feedback aren't
 * here: iOS plays notification sounds itself, and the iPhone has no This didn't help. Pair with your PC slides in over
 * the page and back out on ←.
 */
@Composable
fun SettingsScreen(deps: SettingsDeps, topBar: PageBar, openPage: (Page) -> Unit) {
  var pairing by remember { mutableStateOf(deps.takeStartPairing()) }
  AnimatedContent(pairing, Modifier.fillMaxSize(), transitionSpec = { push(forward = targetState) }, label = "pairing") { open ->
    if (open) PairScreen(deps.sync, onClose = { pairing = false }) else SettingsList(deps, topBar, openPage, onPair = { pairing = true })
  }
}

@Composable
private fun SettingsList(deps: SettingsDeps, topBar: PageBar, openPage: (Page) -> Unit, onPair: () -> Unit) {
  val evening = deps.evening
  // Today, and the day a new shift goes on, which follows it until another is picked. Looked at again each half
  // minute and when the app comes back to the front, so the page is right after midnight or a night in the back.
  val shiftDay = remember(evening) { ShiftDay { evening.now().date } }
  val days by shiftDay.state.collectAsState()
  LaunchedEffect(shiftDay) {
    while (true) {
      delay(30_000)
      shiftDay.checkDay()
    }
  }
  LaunchedEffect(shiftDay) { deps.dayChecks.collect { shiftDay.checkDay() } }
  val today = days.today
  val shiftDate = days.date
  var pickingDate by remember { mutableStateOf(false) }
  var stopFor by remember { mutableStateOf<String?>(null) }
  var license by remember { mutableStateOf(false) }
  val scheduleEditing = remember { ScheduleEditing() }
  val backup = remember(deps.backup) { deps.backup?.let(::BackupState) }

  Box(Modifier.fillMaxSize().background(WaypointTheme.colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(SettingsWords.TITLE) {}
      Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageTitle(SettingsWords.TITLE)
        deps.look?.let { LookSection(it) }
        WorkSection(evening, deps.afterEveningChange, today, shiftDate, onPickDate = { pickingDate = true })
        deps.schedule?.let { ScheduleSection(it, scheduleEditing, deps.afterEveningChange) }
        deps.calendars?.let { CalendarSection(it) }
        deps.leave?.let { LeaveSection(it) }
        BedtimeLink { openPage(Page.Bedtime) }
        SummariesSection(evening, deps.afterEveningChange)
        BudgetSection(evening, deps.afterEveningChange)
        SyncSection(deps.sync, onPair = onPair, onAskStop = { stopFor = it })
        if (backup != null) BackupSection(backup, deps.backup!!.backups)
        AboutSection(deps.version, onLicense = { license = true })
      }
    }

    ScheduleDialogs(scheduleEditing, today)
    PickDayDialog(
      if (pickingDate) PickDayRequest("Work", shiftDate, asksForTime = false, confirm = "Choose") else null,
      today = today,
      onPicked = { date: LocalDate, _ ->
        shiftDay.pick(date)
        pickingDate = false
      },
      onDismiss = { pickingDate = false },
    )
    CenterDialog(stopFor, onClose = { stopFor = null }) { _ ->
      Words(SyncWords.STOP_QUESTION, WaypointTheme.type.bodyLarge)
      DialogButtons(
        SyncWords.STOP_CONFIRM,
        onConfirm = {
          stopFor = null
          stopSyncing(deps.sync)
        },
        onDismiss = { stopFor = null },
      )
    }
    LicenseDialog(license, onClose = { license = false })
    if (backup != null) RestoreDialog(backup)
  }
}

/** Settings, Bedtime: one line that opens the Bedtime page, where its settings are, so they're in one place. */
@Composable
private fun BedtimeLink(onOpen: () -> Unit) {
  GroupHeading(SettingsWords.BEDTIME)
  Panel(rows = listOf { PanelLine(SettingsWords.BEDTIME_LINE, detail = SettingsWords.BEDTIME_DETAIL, opens = true, onClick = onOpen) })
}

/**
 * Settings, Morning and Sunday summaries: the PC's briefing and weekly reset, as notifications on this phone. The
 * switches are this phone's own (EveningLocal, in NSUserDefaults), so they never sync.
 */
@Composable
private fun SummariesSection(evening: EveningStore, after: suspend () -> Unit) {
  val scope = rememberCoroutineScope()
  val local = evening.local
  var morning by remember { mutableStateOf(local.briefingOn) }
  var sunday by remember { mutableStateOf(local.weekOn) }
  GroupHeading(SettingsWords.SUMMARIES)
  Note(SettingsWords.SAVED_AS_YOU_GO, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, bottom = 8.dp))
  CheckRow(
    SettingsWords.MORNING,
    morning,
    onCheckedChange = {
      local.briefingOn = it
      morning = it
      scope.launch { after() }
    },
    last = false,
  )
  CheckRow(
    SettingsWords.SUNDAY,
    sunday,
    onCheckedChange = {
      local.weekOn = it
      sunday = it
      scope.launch { after() }
    },
    last = true,
  )
  Note(SettingsWords.SUMMARIES_NOTE, Modifier.padding(start = PageMargins.Start, end = PageMargins.End, top = 8.dp))
}

/** Settings, About: the version, and the font's license, which the license asks to ship with the font. */
@Composable
private fun AboutSection(version: String, onLicense: () -> Unit) {
  GroupHeading(SettingsWords.ABOUT)
  Panel(
    rows =
      listOf(
        { PanelLine(SettingsWords.VERSION, value = version) },
        { PanelLine(SettingsWords.FONT, detail = SettingsWords.FONT_LICENSE, opens = true, onClick = onLicense) },
      )
  )
}

/** The font's license, read from the copy bundled beside the font. */
@OptIn(ExperimentalResourceApi::class)
@Composable
private fun BoxScope.LicenseDialog(open: Boolean, onClose: () -> Unit) {
  val text by produceState("", open) { if (open && value.isEmpty()) value = runCatching { Res.readBytes(LICENSE_FILE).decodeToString() }.getOrDefault("") }
  CenterDialog(open, onClose, heading = SettingsWords.LICENSE_TITLE) {
    Words(text, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText)
    PrimaryButton(SyncWords.CLOSE, onClose)
  }
}

/** The OFL text bundled with Selawik in composeResources. */
private const val LICENSE_FILE = "font/Selawik-OFL.txt"
