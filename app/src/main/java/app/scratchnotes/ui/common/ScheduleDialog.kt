package app.scratchnotes.ui.common

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Two-step schedule picker: date first, then an optional time
 * ("All day" skips the time). Used by the editor and note detail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleDialog(
    initialMillis: Long?,
    initialAllDay: Boolean,
    onConfirm: (utcMillis: Long, allDay: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val initial = initialMillis?.let { Instant.ofEpochMilli(it).atZone(zone) }

    // DatePicker works in UTC-midnight millis for the selected day.
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = (initial?.toLocalDate() ?: LocalDate.now())
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    )
    val initialTime = if (initial != null && !initialAllDay) initial.toLocalTime() else LocalTime.of(9, 0)
    val timeState = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
    )

    var pickedDate by remember { mutableStateOf<LocalDate?>(null) }

    fun finish(date: LocalDate, time: LocalTime?) {
        val local = if (time != null) date.atTime(time) else date.atStartOfDay()
        onConfirm(local.atZone(zone).toInstant().toEpochMilli(), time == null)
    }

    if (pickedDate == null) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    onClick = {
                        val millis = dateState.selectedDateMillis ?: return@TextButton
                        pickedDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    },
                    enabled = dateState.selectedDateMillis != null,
                ) { Text("Next") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            },
        ) {
            DatePicker(state = dateState, showModeToggle = false)
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Time") },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    finish(pickedDate!!, LocalTime.of(timeState.hour, timeState.minute))
                }) { Text("Set time") }
            },
            dismissButton = {
                TextButton(onClick = { finish(pickedDate!!, null) }) { Text("All day") }
            },
        )
    }
}
