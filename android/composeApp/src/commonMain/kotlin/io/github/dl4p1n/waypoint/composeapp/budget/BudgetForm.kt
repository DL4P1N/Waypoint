package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.Reveal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.BudgetText
import io.github.dl4p1n.waypoint.budget.OpReply
import io.github.dl4p1n.waypoint.budget.TypedMoney
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme
import io.github.dl4p1n.waypoint.composeapp.ui.CenterDialog
import io.github.dl4p1n.waypoint.composeapp.ui.ChoiceChip
import io.github.dl4p1n.waypoint.composeapp.ui.DayPicking
import io.github.dl4p1n.waypoint.composeapp.ui.DialogButtons
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.MoneyField
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayDialog
import io.github.dl4p1n.waypoint.composeapp.ui.PickDayRequest
import io.github.dl4p1n.waypoint.composeapp.ui.Words
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/*
 * The Budget page's small forms, the Android app's BudgetForm.kt (the PC's BudgetFormWindow): a heading, a few fields,
 * and the main button, which hands them to the form's submit. A reply that asks something, or answers a question like
 * "Can I afford this?", shows in the form and keeps it open; anything else closes it. On the iPhone it's a
 * [CenterDialog] over the page, and a date is picked in the shared Pick a date dialog.
 */

/** One pick in a form's row of choices. */
data class FormChoice(val label: String, val value: Any?)

/** A part of a Budget form. [visibleWhen] reads the form as it is. */
sealed interface FormField {
  val key: String
  val visibleWhen: ((FormValues) -> Boolean)?
}

/**
 * A text box with its hint inside. A [money] one must hold an amount, or nothing. A [label] goes over the box too, for
 * a box that starts filled in, whose hint wouldn't show.
 */
data class TextBox(
  override val key: String,
  val hint: String,
  val initial: String = "",
  val money: Boolean = false,
  val number: Boolean = false,
  override val visibleWhen: ((FormValues) -> Boolean)? = null,
  val label: String? = null,
) : FormField

/** A row of choices, the first picked unless [selected] matches one's value. */
data class ChoiceBox(
  override val key: String,
  val label: String,
  val choices: List<FormChoice>,
  val selected: Any? = null,
  override val visibleWhen: ((FormValues) -> Boolean)? = null,
) : FormField

/** A date, picked from a calendar. [quick] puts Today and Yesterday beside it, since most purchases are added the day of or the day after. */
data class DateBox(
  override val key: String,
  val label: String,
  val initial: LocalDate,
  val quick: Boolean = false,
  override val visibleWhen: ((FormValues) -> Boolean)? = null,
) : FormField

/** A line of plain text, such as what's already set. */
data class NoteLine(val text: String) : FormField {
  override val key: String get() = ""
  override val visibleWhen: ((FormValues) -> Boolean)? get() = null
}

/** What was typed and picked. Text is trimmed, as the PC reads it. */
class FormValues(private val texts: Map<String, String>, private val choices: Map<String, Any?>, private val dates: Map<String, LocalDate>, private val today: LocalDate) {
  fun text(key: String): String = texts[key]?.trim().orEmpty()

  /** The box's amount, or null when it isn't one or could be read two ways ("1,250"); see TypedMoney. */
  fun cents(key: String): Long? = TypedMoney.cents(text(key))

  fun choice(key: String): Any? = choices[key]

  fun date(key: String): LocalDate = dates[key] ?: today
}

/** One form: its heading, fields, main button and the button that closes it, and what saving does. */
class FormSpec(
  val heading: String,
  val button: String,
  val fields: List<FormField>,
  val cancel: String = "Cancel",
  val submit: suspend (FormValues) -> OpReply?,
)

/** A box is named for what goes in it ("Price"), while the example stays as its hint. */
fun fieldName(hint: String): String {
  val example = hint.indexOf(", such as")
  return if (example > 0) hint.substring(0, example) else hint
}

/** A date box's day being picked, and where the day goes. */
private class DateAsk(val box: DateBox, val current: LocalDate, val set: (LocalDate) -> Unit)

/**
 * [spec]'s form over the page while it isn't null, and the Pick a date dialog over the form when one of its dates is
 * tapped. Put it last in the screen's root Box. [onDone] gets the reply that closed it.
 */
@Composable
fun BoxScope.BudgetFormDialog(spec: FormSpec?, today: LocalDate, onDone: (OpReply?) -> Unit, onDismiss: () -> Unit) {
  var asking by remember { mutableStateOf<DateAsk?>(null) }
  CenterDialog(spec, onDismiss, heading = { it.heading }) { shown ->
    FormContent(shown, today, onDone, onDismiss, onPickDate = { asking = it })
  }
  PickDayDialog(
    asking?.let { PickDayRequest(it.box.label, it.current, asksForTime = false, confirm = DayPicking.CHOOSE) },
    today,
    onPicked = { day, _ -> asking?.let { it.set(day) } },
    onDismiss = { asking = null },
  )
}

@Composable
private fun FormContent(spec: FormSpec, today: LocalDate, onDone: (OpReply?) -> Unit, onDismiss: () -> Unit, onPickDate: (DateAsk) -> Unit) {
  val texts = remember(spec) { mutableStateMapOf<String, String>().apply { spec.fields.filterIsInstance<TextBox>().forEach { put(it.key, it.initial) } } }
  val choices =
    remember(spec) {
      mutableStateMapOf<String, Any?>().apply {
        spec.fields.filterIsInstance<ChoiceBox>().forEach { box -> put(box.key, (box.choices.firstOrNull { it.value == box.selected } ?: box.choices.firstOrNull())?.value) }
      }
    }
  val dates = remember(spec) { mutableStateMapOf<String, LocalDate>().apply { spec.fields.filterIsInstance<DateBox>().forEach { put(it.key, it.initial) } } }
  var answer by remember(spec) { mutableStateOf<String?>(null) }
  var saving by remember(spec) { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val values = FormValues(texts.toMap(), choices.toMap(), dates.toMap(), today)
  fun shown(field: FormField) = field.visibleWhen?.invoke(values) ?: true

  fun save() {
    if (saving) return
    val badMoney = spec.fields.filterIsInstance<TextBox>().firstOrNull { it.money && shown(it) && values.text(it.key).isNotEmpty() && values.cents(it.key) == null }
    if (badMoney != null) {
      // An amount that could be two ("1,250") is asked about, never guessed.
      answer = TypedMoney.problem(values.text(badMoney.key))
      return
    }
    saving = true
    scope.launch {
      val reply =
        try {
          spec.submit(values)
        } finally {
          saving = false
        }
      if (reply != null && reply.isAnswer) answer = reply.text else onDone(reply)
    }
  }

  val colors = WaypointTheme.colors
  Column {
    // A box that comes with a choice (visibleWhen) opens in place, and folds away when the choice changes back.
    spec.fields.forEach { field ->
      Reveal(shown(field)) {
        Column {
          when (field) {
            is NoteLine -> Words(field.text, WaypointTheme.type.bodyMedium, Modifier.padding(top = 6.dp), color = colors.secondaryText)
            is TextBox -> {
              val modifier = Modifier.fillMaxWidth().padding(top = if (field.label != null) 12.dp else 10.dp)
              if (field.money) {
                MoneyField(
                  value = texts[field.key].orEmpty(),
                  onValueChange = { texts[field.key] = it },
                  modifier = modifier,
                  label = field.label,
                  hint = field.hint,
                  description = fieldName(field.hint),
                )
              } else {
                Field(
                  value = texts[field.key].orEmpty(),
                  onValueChange = { texts[field.key] = it },
                  modifier = modifier,
                  label = field.label,
                  hint = field.hint,
                  description = fieldName(field.hint),
                  keyboardType = if (field.number) KeyboardType.Number else KeyboardType.Text,
                  capitalization = if (field.number) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                )
              }
            }
            is ChoiceBox -> {
              FieldLabel(field.label)
              FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                field.choices.forEach { choice -> ChoiceChip(choice.label, selected = choices[field.key] == choice.value, onClick = { choices[field.key] = choice.value }) }
              }
            }
            is DateBox -> {
              val day = dates[field.key] ?: field.initial
              FieldLabel(field.label)
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (field.quick) {
                  OutlinedButton("Today", { dates[field.key] = today }, small = true)
                  OutlinedButton("Yesterday", { dates[field.key] = today.minus(1, DateTimeUnit.DAY) }, small = true)
                }
                OutlinedButton(
                  BudgetText.dayAndDate(day),
                  { onPickDate(DateAsk(field, day) { dates[field.key] = it }) },
                  small = true,
                  description = "${field.label}, ${BudgetText.dayAndDate(day)}",
                )
              }
            }
          }
        }
      }
    }
    Appearing(answer) { Answer(it) }
    DialogButtons(spec.button, ::save, onDismiss, Modifier.padding(top = 16.dp), dismiss = spec.cancel, confirmEnabled = !saving)
  }
}

@Composable
private fun FieldLabel(text: String) {
  Words(text, WaypointTheme.type.labelMedium, Modifier.padding(top = 12.dp, bottom = 6.dp), color = WaypointTheme.colors.secondaryText)
}

/**
 * A longer answer leads with its first line in SemiBold, and anything after a blank line is what it rests on, smaller
 * and quieter, so it can be read at a glance.
 */
@Composable
private fun Answer(text: String) {
  val colors = WaypointTheme.colors
  val split = text.indexOf("\n\n")
  val main = if (split >= 0) text.substring(0, split) else text
  val details = if (split >= 0) text.substring(split + 2) else null
  val lineEnd = main.indexOf('\n')
  val shown = buildAnnotatedString {
    if (lineEnd >= 0) {
      withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(main.substring(0, lineEnd)) }
      append(main.substring(lineEnd))
    } else {
      append(main)
    }
    if (!details.isNullOrBlank()) {
      append("\n\n")
      withStyle(SpanStyle(fontSize = 13.sp, color = colors.secondaryText)) { append(details) }
    }
  }
  BasicText(
    shown,
    Modifier.padding(top = 12.dp).semantics {
      liveRegion = LiveRegionMode.Polite
      contentDescription = text
    },
    style = WaypointTheme.type.bodyMedium.copy(color = colors.text),
  )
}
