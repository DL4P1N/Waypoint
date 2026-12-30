package io.github.dl4p1n.waypoint.composeapp.waiting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.nav.Page
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.ActionMenu
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.BottomSheet
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChips
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOption
import io.github.dl4p1n.waypoint.composeapp.ui.MenuOptionLine
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.Rule
import io.github.dl4p1n.waypoint.composeapp.ui.EmptyLine
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageBar
import io.github.dl4p1n.waypoint.composeapp.ui.PageTitle
import io.github.dl4p1n.waypoint.composeapp.ui.PanelRow
import io.github.dl4p1n.waypoint.composeapp.ui.PlusGlyph
import io.github.dl4p1n.waypoint.composeapp.ui.RowEnd
import io.github.dl4p1n.waypoint.composeapp.ui.RowMore
import io.github.dl4p1n.waypoint.composeapp.ui.SquareButton
import io.github.dl4p1n.waypoint.composeapp.ui.SubLine
import io.github.dl4p1n.waypoint.composeapp.ui.UndoBar
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import io.github.dl4p1n.waypoint.composeapp.ui.calmItem
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.todo.TodoModel
import io.github.dl4p1n.waypoint.todo.TodoRows
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** "To follow up": the waits whose day came. */
private const val DUE_HEADING = "To follow up"

/** "Later": the waits still quiet. */
private const val LATER_HEADING = "Later"

/** How to add one, under the empty page's line. */
private const val HOW_TO_ADD = "Pick Waiting on someone... in a To do item's ⋯, or tap + here."

/**
 * Waiting on, the Android app's Waiting on entry on To do as a page of its own: every open wait, soonest follow-up
 * first, those whose day came under "To follow up" with a red bar and Follow up and Still waiting at hand, the rest
 * under "Later". A row's ⋯ (or a tap on it) has Copy follow-up draft, Still waiting and Not waiting anymore, as
 * Android's row menu. The + picks an open To do item to wait on someone for, with the same form as To do's ⋯. The
 * logic is the shared WaitingStore, through [WaitingModel].
 */
@Composable
fun WaitingOnScreen(model: WaitingModel, todo: TodoModel, topBar: PageBar) {
  val state by model.state.collectAsState()
  val todoState by todo.state.collectAsState()
  val colors = WaypointTheme.colors
  var menuFor by remember { mutableStateOf<Waiting?>(null) }
  var stillFor by remember { mutableStateOf<Waiting?>(null) }
  var picking by remember { mutableStateOf(false) }
  var formFor by remember { mutableStateOf<ItemEntity?>(null) }
  val copy = rememberCopyFollowUp(model)
  val followUp = { waiting: Waiting ->
    copy(waiting)
    model.followedUp(waiting.itemId)
  }
  // A message from To do's menu isn't about this page, and this page's isn't about To do's.
  DisposableEffect(model) {
    model.closeBar()
    onDispose { model.closeBar() }
  }

  Box(Modifier.fillMaxSize().background(colors.background)) {
    Column(Modifier.fillMaxSize()) {
      topBar(Page.WaitingOn.label) {
        SquareButton(WaitingOn.WAITING_ON_SOMEONE, { picking = true }) { PlusGlyph() }
      }
      LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title") { PageTitle(Page.WaitingOn.label) }
        if (state.loaded) item(key = "summary") { SubLine(state.summary, calmItem()) }
        if (state.loaded && state.waits.isEmpty()) item(key = "empty") { EmptyLine(HOW_TO_ADD, calmItem()) }
        val today = state.today
        waitGroup(DUE_HEADING, state.due, today, due = true, onMenu = { menuFor = it }, onFollowUp = followUp, onStill = { stillFor = it })
        waitGroup(LATER_HEADING, state.later, today, due = false, onMenu = { menuFor = it }, onFollowUp = followUp, onStill = { stillFor = it })
      }
      Appearing(state.bar) { bar -> UndoBar(bar.text, showUndo = false, onUndo = {}, onClose = model::closeBar) }
    }

    ActionMenu(
      menuFor,
      onClose = { menuFor = null },
      heading = { it.title },
      options = { waiting -> followUpOptions(waiting, model, onCopy = { copy(waiting) }, onStill = { stillFor = waiting }) },
    )
    StillWaitingMenu(stillFor, model, onClose = { stillFor = null })
    val waiting = state.byItem
    PickItemSheet(
      picking,
      todoState.groups.flatMap { it.rows }.filter { WaitingOn.canWait(it) && it.id !in waiting },
      onPick = {
        picking = false
        formFor = it
      },
      onClose = { picking = false },
    )
    WaitingForm(formFor, model, onClose = { formFor = null })
  }
}

/** One group: its heading, then its waits in one panel. Nothing when it's empty. */
private fun LazyListScope.waitGroup(
  heading: String,
  waits: List<Waiting>,
  today: LocalDate?,
  due: Boolean,
  onMenu: (Waiting) -> Unit,
  onFollowUp: (Waiting) -> Unit,
  onStill: (Waiting) -> Unit,
) {
  if (waits.isEmpty()) return
  item(key = "heading-$heading") { Box(calmItem()) { GroupHeading(heading) } }
  waits.forEachIndexed { at, waiting ->
    item(key = "wait-${waiting.itemId}") {
      WaitRow(waiting, today, due, last = at == waits.lastIndex, onMenu = onMenu, onFollowUp = onFollowUp, onStill = onStill, modifier = calmItem())
    }
  }
}

/**
 * A wait: the red bar when it's due, its title over "Waiting on Prof. Quill until Thu, Nov 12", the follow-up day on
 * the right, and the ⋯. A due one has Follow up and Still waiting under its words, the nudge's two answers.
 */
@Composable
private fun WaitRow(
  waiting: Waiting,
  today: LocalDate?,
  due: Boolean,
  last: Boolean,
  onMenu: (Waiting) -> Unit,
  onFollowUp: (Waiting) -> Unit,
  onStill: (Waiting) -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = WaypointTheme.colors
  PanelRow(
    last = last,
    modifier = modifier,
    mark = if (due) colors.urgent else null,
    onClick = { onMenu(waiting) },
    onClickLabel = "Options",
    padding = PaddingValues(start = 14.dp, end = 0.dp),
  ) {
    Column(Modifier.weight(1f).padding(top = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.Center) {
      Words(waiting.title, WaypointTheme.type.bodyLarge.copy(fontWeight = if (due) FontWeight.SemiBold else FontWeight.Normal))
      WaitingOn.detail(waiting)?.let { Words(it, WaypointTheme.type.bodyMedium, Modifier.padding(top = 2.dp), color = colors.secondaryText) }
      if (due) {
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(WaitingOn.FOLLOW_UP, { onFollowUp(waiting) }, small = true, description = "${WaitingOn.FOLLOW_UP} with ${waiting.who}")
          OutlinedButton(WaitingOn.STILL_WAITING, { onStill(waiting) }, small = true, description = "${WaitingOn.STILL_WAITING} on ${waiting.who}")
        }
      }
    }
    RowEnd(today?.let { WaitingOn.whenOf(waiting.followUpOn, it).replaceFirstChar(Char::uppercase) })
    RowMore("More for ${waiting.title}") { onMenu(waiting) }
  }
}

/**
 * A wait's own lines in a row menu, Android's follow-up part: Copy follow-up draft, Still waiting (which opens its
 * choices) and Not waiting anymore. To do's ⋯ shows them too.
 */
fun followUpOptions(waiting: Waiting, model: WaitingModel, onCopy: () -> Unit, onStill: () -> Unit): List<MenuOption> =
  listOf(
    MenuOption(WaitingOn.COPY_DRAFT, onCopy, startsGroup = true),
    MenuOption("${WaitingOn.STILL_WAITING}  ›", onStill),
    MenuOption(WaitingOn.NOT_WAITING, { model.stop(waiting.itemId) }),
  )

/**
 * Still waiting's choices while [waiting] isn't null, as Android's submenu: a few more days, next week, or Pick a
 * date..., which opens the day picker ("Wait until then"). Keep it in the screen's root Box whether or not it's open,
 * so the picker stays up after the menu closes.
 */
@Composable
fun BoxScope.StillWaitingMenu(waiting: Waiting?, model: WaitingModel, onClose: () -> Unit) {
  var picking by remember { mutableStateOf<Waiting?>(null) }
  val today = model.today()
  ActionMenu(
    waiting,
    onClose,
    heading = { "${WaitingOn.STILL_WAITING} on ${it.who}" },
    options = { shown ->
      val week = today.plus(7, DateTimeUnit.DAY)
      listOf(
        MenuOption("${WaitingOn.A_FEW_MORE_DAYS}, ${dayWords(WaitingOn.defaultFollowUp(today), today)}", { model.stillWaiting(shown.itemId, null) }),
        MenuOption("${WaitingOn.NEXT_WEEK}, ${dayWords(week, today)}", { model.stillWaiting(shown.itemId, week) }),
        MenuOption(WaitingOn.PICK_A_DATE, { picking = shown }),
      )
    },
  )
  val asked = picking
  PickDayDialog(
    asked?.let { PickDayRequest(it.title, WaitingOn.defaultFollowUp(today), asksForTime = false, confirm = WaitingOn.WAIT_UNTIL_THEN) },
    today,
    onPicked = { day, _ -> asked?.let { model.stillWaiting(it.itemId, day) } },
    onDismiss = { picking = null },
  )
}

private fun dayWords(day: LocalDate, today: LocalDate): String = TodoRows.dayLabel(day, today)

/**
 * The PC's Waiting on form while [item] isn't null, for an item that's already listed: its title, then Who, Check
 * back (the usual few days first, so only Who needs typing) and their email, as Android's WaitingDialog.
 */
@Composable
fun BoxScope.WaitingForm(item: ItemEntity?, model: WaitingModel, onClose: () -> Unit) {
  CenterDialog(item, onClose, heading = { WaitingOn.FORM_TITLE }) { shown -> WaitingFormContent(shown, model, onClose) }
}

@Composable
private fun WaitingFormContent(item: ItemEntity, model: WaitingModel, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  val choices = remember(item.id) { WaitingOn.choices(model.today()) }
  var who by remember(item.id) { mutableStateOf("") }
  var email by remember(item.id) { mutableStateOf("") }
  var picked by remember(item.id) { mutableStateOf(choices.first()) }
  var problem by remember(item.id) { mutableStateOf<String?>(null) }
  var saving by remember(item.id) { mutableStateOf(false) }
  val focus = remember { FocusRequester() }
  val emailFocus = remember { FocusRequester() }
  LaunchedEffect(item.id) { focus.requestFocus() }
  val save = {
    problem = WaitingOn.problem(who, email)
    if (problem == null && !saving) {
      saving = true
      scope.launch {
        val said = model.mark(item.id, who.trim(), picked.second, email.trim().ifEmpty { null })
        saving = false
        if (said == null) onClose() else problem = said
      }
    }
  }
  Words(item.title, WaypointTheme.type.bodyMedium, color = WaypointTheme.colors.secondaryText)
  Field(
    who,
    {
      who = it
      problem = null
    },
    Modifier.fillMaxWidth().focusRequester(focus),
    label = WaitingOn.WHO,
    hint = "Prof. Quill",
    problem = problem?.takeIf { it == WaitingOn.SAY_WHO },
    imeAction = ImeAction.Next,
    capitalization = KeyboardCapitalization.Words,
    // Next goes on to the email box, past the choices between.
    onAction = { emailFocus.requestFocus() },
  )
  Column {
    Words(WaitingOn.CHECK_BACK, WaypointTheme.type.labelMedium, Modifier.padding(bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
    ChoiceChips(choices, picked, { picked = it }, label = { it.first })
  }
  Field(
    email,
    {
      email = it
      problem = null
    },
    Modifier.fillMaxWidth().focusRequester(emailFocus),
    label = WaitingOn.EMAIL,
    hint = "name@example.edu",
    problem = problem?.takeIf { it != WaitingOn.SAY_WHO },
    keyboardType = KeyboardType.Email,
    capitalization = KeyboardCapitalization.None,
    onAction = save,
  )
  DialogButtons("Save", onConfirm = save, onDismiss = onClose)
}

/** The + on Waiting on: the open To do items that can wait on someone, to pick one for the form. */
@Composable
private fun BoxScope.PickItemSheet(open: Boolean, items: List<ItemEntity>, onPick: (ItemEntity) -> Unit, onClose: () -> Unit) {
  BottomSheet(open, onClose, heading = WaitingOn.WAITING_ON_SOMEONE) {
    if (items.isEmpty()) EmptyLine("Nothing open on To do can wait on someone. Add it on To do first.", Modifier.padding(bottom = 8.dp))
    items.forEach { item -> MenuOptionLine(MenuOption(item.title, { onPick(item) })) }
    Rule()
    MenuOptionLine(MenuOption("Cancel", onClose))
    Spacer(Modifier.height(4.dp))
  }
}

/**
 * Copy follow-up draft, as the Android app's copyFollowUp: the draft goes on the clipboard and, with an address
 * known, a new email holding it opens in the mail app. Nothing is ever sent from here.
 */
@Composable
fun rememberCopyFollowUp(model: WaitingModel): (Waiting) -> Unit {
  @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
  val links = LocalUriHandler.current
  return remember(model, clipboard, links) {
    { waiting ->
      val draft = WaitingOn.draft(waiting)
      clipboard.setText(AnnotatedString(draft))
      waiting.email?.let { openMail(links, it, WaitingOn.subject(waiting), draft) }
      model.copied(waiting)
    }
  }
}

private fun openMail(links: UriHandler, address: String, subject: String, body: String) {
  val uri = "mailto:${encode(address, keep = "@")}?subject=${encode(subject)}&body=${encode(body)}"
  // No mail app set up: the copy is still there to paste.
  runCatching { links.openUri(uri) }
}

/** Percent-encodes [text] for a mailto link, UTF-8, leaving letters, digits, -._~ and [keep] as they are. */
internal fun encode(text: String, keep: String = ""): String =
  buildString {
    for (byte in text.encodeToByteArray()) {
      val c = byte.toInt().toChar()
      if (byte >= 0 && (c.isLetterOrDigit() || c in "-._~" || c in keep)) append(c)
      else append('%').append(((byte.toInt() and 0xFF) or 0x100).toString(16).substring(1).uppercase())
    }
  }
