package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.composeapp.theme.WaypointTheme

/*
 * Form fields, the style guide's input as [Input] (Parts.kt) draws it: square, the surface, a 1 dp #7A7A7A frame, 2 dp
 * white while typing and red with a problem, 44 dp high, the hint inside in quiet words. A [Field] adds what a form
 * needs around it: a label over it and the problem under it, read out by VoiceOver.
 */

/**
 * A labelled box in a form: [label] over it in secondary words, the box, and [problem] under it (the frame turns red
 * and VoiceOver reads it). [prefix] sits in the box before the words, quiet ("$"). The keyboard's action key runs
 * [onAction] and then puts the keyboard away, unless the box takes [several] lines one after another (a step), where
 * it stays up until the key is pressed on an empty box. Turn [autoCorrect] off for a code, so the keyboard doesn't
 * change what's typed.
 */
@Composable
fun Field(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  label: String? = null,
  hint: String? = null,
  problem: String? = null,
  description: String? = label ?: hint,
  prefix: String? = null,
  singleLine: Boolean = true,
  maxLines: Int = if (singleLine) 1 else 6,
  keyboardType: KeyboardType = KeyboardType.Text,
  imeAction: ImeAction = ImeAction.Done,
  capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
  enabled: Boolean = true,
  autoCorrect: Boolean = true,
  minHeight: Dp = 44.dp,
  several: Boolean = false,
  onAction: () -> Unit = {},
) {
  val colors = WaypointTheme.colors
  val focus = LocalFocusManager.current
  var focused by remember { mutableStateOf(false) }
  Column(modifier) {
    if (label != null) Words(label, WaypointTheme.type.labelMedium, Modifier.padding(bottom = 6.dp), color = colors.secondaryText)
    BasicTextField(
      value = value,
      onValueChange = onValueChange,
      enabled = enabled,
      singleLine = singleLine,
      maxLines = maxLines,
      textStyle = WaypointTheme.type.bodyLarge.copy(color = if (enabled) colors.text else colors.quiet),
      cursorBrush = SolidColor(colors.text),
      keyboardOptions = KeyboardOptions(capitalization = capitalization, autoCorrectEnabled = autoCorrect, keyboardType = keyboardType, imeAction = imeAction),
      keyboardActions = keyboardActions(focus, several, value, onAction),
      modifier =
        Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics {
          if (description != null) contentDescription = description
          if (problem != null) error(problem)
        },
      decorationBox = { inner -> FieldFrame(focused, problem != null, hint.takeIf { value.isEmpty() }, prefix, minHeight, inner) },
    )
    Appearing(problem) { shown ->
      Words(shown, WaypointTheme.type.bodyMedium, Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = colors.secondaryText)
    }
  }
}

/**
 * A money box: "$" before the amount, the number keyboard with a point, and only digits, one point and commas let in.
 * Read what's typed with [MoneyText.cents]; when that's null, pass [MoneyText.BAD_MONEY] as the [problem].
 */
@Composable
fun MoneyField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  label: String? = null,
  hint: String? = "0.00",
  problem: String? = null,
  description: String? = label ?: "Amount",
  imeAction: ImeAction = ImeAction.Done,
  onAction: () -> Unit = {},
) {
  Field(
    value = value,
    onValueChange = { typed -> onValueChange(MoneyText.clean(typed)) },
    modifier = modifier,
    label = label,
    hint = hint,
    problem = problem,
    description = description,
    prefix = "$",
    keyboardType = KeyboardType.Decimal,
    imeAction = imeAction,
    capitalization = KeyboardCapitalization.None,
    onAction = onAction,
  )
}

/** Reading and writing a money box, as the Android app's BudgetOps.parseCents does. */
object MoneyText {
  /** What a form says when a money box holds something that isn't an amount. */
  const val BAD_MONEY = "Try an amount like 12.50."

  /** Only what an amount can hold: digits, commas and at most one point ("$" is drawn, not typed). */
  fun clean(typed: String): String {
    val out = StringBuilder()
    var point = false
    for (c in typed) {
      when {
        c.isDigit() || c == ',' -> out.append(c)
        c == '.' && !point -> {
          point = true
          out.append(c)
        }
      }
    }
    return out.toString()
  }

  /**
   * The amount in cents, rounding half up past two places: "12.5" is 1250, "$1,200" is 120000, ".99" is 99. Null for
   * blank or anything that isn't an amount.
   */
  fun cents(text: String): Long? {
    val clean = text.trim().replace("$", "").replace(",", "")
    if (!Regex("\\d+\\.?\\d*|\\.\\d+").matches(clean)) return null
    val whole = clean.substringBefore('.').ifEmpty { "0" }
    val fraction = clean.substringAfter('.', "")
    if (whole.length > 15) return null
    val cents = (fraction + "00").take(2).toLong()
    val roundUp = fraction.length > 2 && fraction[2] >= '5'
    return whole.toLong() * 100 + cents + if (roundUp) 1 else 0
  }

  /** Cents as a box shows them: 1250 is "12.50", 120000 is "1200.00". */
  fun show(cents: Long): String {
    val sign = if (cents < 0) "-" else ""
    val abs = if (cents < 0) -cents else cents
    return "$sign${abs / 100}.${(abs % 100).toString().padStart(2, '0')}"
  }
}

@Composable
private fun FieldFrame(focused: Boolean, problem: Boolean, hint: String?, prefix: String?, minHeight: Dp, inner: @Composable () -> Unit) {
  val colors = WaypointTheme.colors
  val edge =
    calmColor(
      when {
        problem -> colors.urgent
        focused -> colors.focus
        else -> colors.inputBorder
      }
    )
  val frame = Modifier.border(if (focused) 2.dp else 1.dp, edge)
  Row(
    Modifier.fillMaxWidth().heightIn(min = minHeight).background(colors.surface).then(frame).padding(horizontal = 12.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (prefix != null) Words(prefix, WaypointTheme.type.bodyLarge, Modifier.padding(end = 4.dp), color = colors.secondaryText)
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
      if (hint != null) Words(hint, WaypointTheme.type.bodyLarge, color = colors.quiet, maxLines = 1)
      inner()
    }
  }
}
