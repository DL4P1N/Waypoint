package io.github.dl4p1n.waypoint.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.budget.MoneyNumber
import io.github.dl4p1n.waypoint.budget.MoneyNumbers
import io.github.dl4p1n.waypoint.evening.EveningReply
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SecondaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import kotlinx.coroutines.launch

object MoneyNumberTags {
  fun box(which: MoneyNumber) = "money-number-${which.key}"

  fun save(which: MoneyNumber) = "money-number-save-${which.key}"

  fun status(which: MoneyNumber) = "money-number-status-${which.key}"
}

/** Settings, Checking minimum and cushion: the PC's part of its Budget settings that isn't about linking banks. */
@Composable
fun BudgetSection() {
  val data = WaypointApp.of(LocalContext.current).evening
  val numbers by remember(data) { data.observeMoneyNumbers() }.collectAsStateWithLifecycle(MoneyNumbers.USUAL)
  BudgetSectionContent(numbers, data::setMoneyNumber)
}

@Composable
fun BudgetSectionContent(numbers: MoneyNumbers, save: suspend (MoneyNumber, String) -> EveningReply) {
  Column {
    SettingsSectionTitle(MoneyNumbers.BALANCES_TITLE)
    MoneyNumberField(MoneyNumber.CheckingMinimum, MoneyNumbers.CHECKING_MINIMUM_LABEL, "Checking minimum in dollars", "Save checking minimum", numbers, save)
    MoneyNumberField(MoneyNumber.CushionTarget, MoneyNumbers.CUSHION_TARGET_LABEL, "Cushion target in dollars", "Save cushion target", numbers, save)
    Note(MoneyNumbers.CUSHION_TARGET_NOTE)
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
  save: suspend (MoneyNumber, String) -> EveningReply,
) {
  val scope = rememberCoroutineScope()
  val used = numbers.box(which)
  var text by remember(used) { mutableStateOf(used) }
  var status by remember { mutableStateOf<String?>(null) }
  FieldLabel(label)
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    WaypointField(
      text,
      { text = it },
      MoneyNumbers.USUAL.box(which),
      Modifier.width(140.dp).testTag(MoneyNumberTags.box(which)).semantics { contentDescription = description },
      keyboardOptions = KeyboardOptions(keyboardType = if (which == MoneyNumber.PayLag) KeyboardType.Number else KeyboardType.Decimal),
    )
    SecondaryButton(
      "Save",
      onClick = {
        val typed = text
        scope.launch {
          val reply = save(which, typed)
          status = reply.text
          // An emptied box shows the usual number again, even when that's what was in use.
          if (!reply.isAnswer && typed.isBlank()) text = MoneyNumbers.USUAL.box(which)
        }
      },
      modifier = Modifier.testTag(MoneyNumberTags.save(which)).semantics { contentDescription = saveDescription },
    )
  }
  StatusNote(status, MoneyNumberTags.status(which))
}
