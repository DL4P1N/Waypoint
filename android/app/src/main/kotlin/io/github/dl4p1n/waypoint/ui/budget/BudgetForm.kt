package io.github.dl4p1n.waypoint.ui.budget

import io.github.dl4p1n.waypoint.ui.common.dialogIn
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dl4p1n.waypoint.ui.common.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.dl4p1n.waypoint.budget.BudgetOps
import io.github.dl4p1n.waypoint.budget.OpReply
import io.github.dl4p1n.waypoint.budget.TypedMoney
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.PickDateDialog
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.coroutines.launch

/** One pick in a form's row of choices. */
data class FormChoice(val label: String, val value: Any?)

/** A part of a Budget form, as the PC's BudgetFormWindow builds them. [visibleWhen] reads the form as it is. */
sealed interface FormField {
  val key: String
  val visibleWhen: ((FormValues) -> Boolean)?
}

/**
 * A text box with its hint inside. A [money] one must hold an amount, or nothing. A [label] goes over the box too,
 * for a box that starts filled in, whose hint wouldn't show.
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

/**
 * One of the Budget page's small forms, the PC's BudgetFormWindow: a heading, a few fields, and Save, which hands
 * them to [submit]. A reply that asks something, or answers a question like "Can I afford this?", shows in the form
 * and keeps it open. Anything else closes it.
 */
class FormSpec(
  val heading: String,
  val button: String,
  val fields: List<FormField>,
  val cancel: String = "Cancel",
  val submit: suspend (FormValues) -> OpReply?,
)

object BudgetFormTags {
  const val FORM = "budget-form"
  const val ANSWER = "budget-form-answer"

  fun field(key: String) = "budget-field-$key"

  fun choice(key: String, label: String) = "budget-choice-$key-$label"
}

private val dateLabel = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

/** A box is named for what goes in it ("Price"), while the example stays as its hint. */
fun fieldName(hint: String): String {
  val example = hint.indexOf(", such as")
  return if (example > 0) hint.substring(0, example) else hint
}

@Composable
fun BudgetFormDialog(spec: FormSpec, today: LocalDate, onDone: (OpReply?) -> Unit, onDismiss: () -> Unit) {
  val colors = WaypointTheme.colors
  val texts = remember(spec) { mutableStateMapOf<String, String>().apply { spec.fields.filterIsInstance<TextBox>().forEach { put(it.key, it.initial) } } }
  val choices = remember(spec) {
    mutableStateMapOf<String, Any?>().apply {
      spec.fields.filterIsInstance<ChoiceBox>().forEach { box -> put(box.key, (box.choices.firstOrNull { it.value == box.selected } ?: box.choices.firstOrNull())?.value) }
    }
  }
  val dates = remember(spec) { mutableStateMapOf<String, LocalDate>().apply { spec.fields.filterIsInstance<DateBox>().forEach { put(it.key, it.initial) } } }
  var answer by remember(spec) { mutableStateOf<String?>(null) }
  var saving by remember(spec) { mutableStateOf(false) }
  var picking by remember(spec) { mutableStateOf<DateBox?>(null) }
  val scope = rememberCoroutineScope()
  val values = FormValues(texts.toMap(), choices.toMap(), dates.toMap(), today)
  fun shown(field: FormField) = field.visibleWhen?.invoke(values) ?: true

  fun save() {
    val badMoney = spec.fields.filterIsInstance<TextBox>().firstOrNull { it.money && shown(it) && values.text(it.key).isNotEmpty() && values.cents(it.key) == null }
    if (badMoney != null) {
      // An amount that could be two ("1,250") is asked about, never guessed.
      answer = TypedMoney.problem(values.text(badMoney.key))
      return
    }
    saving = true
    scope.launch {
      val reply = try {
        spec.submit(values)
      } finally {
        saving = false
      }
      if (reply != null && reply.isAnswer) answer = reply.text else onDone(reply)
    }
  }

  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(
      color = colors.surface,
      contentColor = colors.text,
      shape = RectangleShape,
      modifier = Modifier.dialogIn().fillMaxWidth().padding(16.dp).border(1.dp, colors.rule).testTag(BudgetFormTags.FORM),
    ) {
      Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
        Text(spec.heading, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp), modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
        spec.fields.filter(::shown).forEach { field ->
          when (field) {
            is NoteLine -> Note(field.text)
            is TextBox -> {
              field.label?.let { FieldLabel(it) }
              WaypointField(
                value = texts[field.key].orEmpty(),
                onValueChange = { texts[field.key] = it },
                placeholder = field.hint,
                keyboardOptions = KeyboardOptions(keyboardType = if (field.money) KeyboardType.Decimal else if (field.number) KeyboardType.Number else KeyboardType.Text),
                modifier = Modifier.fillMaxWidth().padding(top = if (field.label != null) 0.dp else 10.dp).semantics { contentDescription = fieldName(field.hint) }.testTag(BudgetFormTags.field(field.key)),
              )
            }
            is ChoiceBox -> {
              FieldLabel(field.label)
              FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                field.choices.forEach { choice ->
                  ChoiceChip(
                    choice.label,
                    selected = choices[field.key] == choice.value,
                    onClick = { choices[field.key] = choice.value },
                    modifier = Modifier.testTag(BudgetFormTags.choice(field.key, choice.label)),
                  )
                }
              }
            }
            is DateBox -> {
              FieldLabel(field.label)
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (field.quick) {
                  SecondaryButton("Today", { dates[field.key] = today }, quiet = true)
                  SecondaryButton("Yesterday", { dates[field.key] = today.minus(1, DateTimeUnit.DAY) }, quiet = true)
                }
                SecondaryButton(
                  (dates[field.key] ?: field.initial).toJavaLocalDate().format(dateLabel),
                  { picking = field },
                  quiet = true,
                  modifier = Modifier.semantics { contentDescription = "${field.label}, ${(dates[field.key] ?: field.initial).toJavaLocalDate().format(dateLabel)}" }.testTag(BudgetFormTags.field(field.key)),
                )
              }
            }
          }
        }
        answer?.let { Answer(it) }
        ButtonPair(confirm = spec.button, onConfirm = ::save, dismiss = spec.cancel, onDismiss = onDismiss, confirmEnabled = !saving, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
      }
    }
  }

  picking?.let { box ->
    PickDateDialog((dates[box.key] ?: box.initial).toJavaLocalDate(), onPicked = { dates[box.key] = it.toKotlinLocalDate() }, onDismiss = { picking = null })
  }
}

@Composable
private fun FieldLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
}

/**
 * A longer answer leads with its first line in SemiBold, and anything after a blank line is what it rests on,
 * smaller and quieter, so it can be read at a glance.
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
  Text(
    shown,
    style = MaterialTheme.typography.bodyMedium,
    color = colors.text,
    modifier = Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag(BudgetFormTags.ANSWER),
  )
}
