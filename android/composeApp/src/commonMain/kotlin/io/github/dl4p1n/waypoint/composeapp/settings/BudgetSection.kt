package io.github.dl4p1n.waypoint.composeapp.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.composeapp.ui.Appearing
import io.github.dl4p1n.waypoint.composeapp.ui.Field
import io.github.dl4p1n.waypoint.composeapp.ui.GroupHeading
import io.github.dl4p1n.waypoint.composeapp.ui.MoneyField
import io.github.dl4p1n.waypoint.composeapp.ui.OutlinedButton
import io.github.dl4p1n.waypoint.composeapp.ui.PageMargins
import io.github.dl4p1n.waypoint.composeapp.ui.savingClick
import io.github.dl4p1n.waypoint.evening.EveningStore
import kotlinx.coroutines.launch

/** Settings, Checking minimum and cushion, as on Android. [after] runs after each change, as for work hours. */
@Composable
internal fun BudgetSection(evening: EveningStore, after: suspend () -> Unit) {
  val numbers by remember(evening) { evening.observeMoneyNumbers() }.collectAsState(MoneyNumbers.USUAL)
  GroupHeading(MoneyNumbers.BALANCES_TITLE)
  Column(Modifier.fillMaxWidth().padding(start = PageMargins.Start, end = PageMargins.End)) {
    MoneyNumberField(MoneyNumber.CheckingMinimum, MoneyNumbers.CHECKING_MINIMUM_LABEL, "Checking minimum in dollars", "Save checking minimum", numbers, evening, after)
    MoneyNumberField(MoneyNumber.CushionTarget, MoneyNumbers.CUSHION_TARGET_LABEL, "Cushion target in dollars", "Save cushion target", numbers, evening, after)
    Note(MoneyNumbers.CUSHION_TARGET_NOTE, Modifier.padding(top = 8.dp))
  }
}

/** One of the money numbers: its box with the number in use, Save, and how that went under it. */
@Composable
internal fun MoneyNumberField(
  which: MoneyNumber,
  label: String,
  description: String,
  saveDescription: String,
  numbers: MoneyNumbers,
  evening: EveningStore,
  after: suspend () -> Unit,
) {
  val scope = rememberCoroutineScope()
  val used = numbers.box(which)
  var text by remember(used) { mutableStateOf(used) }
  var status by remember { mutableStateOf<String?>(null) }
  FieldLabel(label)
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    val hint = MoneyNumbers.USUAL.box(which)
    when (which) {
      MoneyNumber.TakeHome -> Field(text, { text = it }, Modifier.width(140.dp), hint = hint, description = description, keyboardType = KeyboardType.Decimal)
      MoneyNumber.PayLag -> Field(text, { text = it }, Modifier.width(140.dp), hint = hint, description = description, keyboardType = KeyboardType.Number)
      else -> MoneyField(text, { text = it }, Modifier.width(140.dp), hint = hint, description = description)
    }
    OutlinedButton(
      "Save",
      onClick = savingClick {
        val typed = text
        scope.launch {
          val reply = evening.setMoneyNumber(which, typed)
          status = reply.text
          // An emptied box shows the usual number again, even when that's what was in use.
          if (!reply.isAnswer && typed.isBlank()) text = MoneyNumbers.USUAL.box(which)
          after()
        }
      },
      description = saveDescription,
    )
  }
  Appearing(status?.takeIf { it.isNotEmpty() }) { StatusWords(it) }
}
