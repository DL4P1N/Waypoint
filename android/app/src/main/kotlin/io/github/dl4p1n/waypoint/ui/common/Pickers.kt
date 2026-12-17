package io.github.dl4p1n.waypoint.ui.common

import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** The calendar picker. Material's picker counts days in UTC, so dates are turned into and out of that. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickDateDialog(initial: LocalDate, onPicked: (LocalDate) -> Unit, onDismiss: () -> Unit, confirm: String = "Choose") {
  val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
  DatePickerDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    confirmButton = {
      TextButton(
        onClick = {
          state.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
          onDismiss()
        }
      ) {
        Text(confirm)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  ) {
    DatePicker(state)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickTimeDialog(initial: LocalTime?, onPicked: (LocalTime) -> Unit, onDismiss: () -> Unit) {
  val start = initial ?: LocalTime.of(9, 0)
  val state = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = false)
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.dialogIn(),
    confirmButton = {
      TextButton(
        onClick = {
          onPicked(LocalTime.of(state.hour, state.minute))
          onDismiss()
        }
      ) {
        Text("Choose")
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    text = { TimePicker(state) },
  )
}
