package com.erictran.sleepsounds

import android.app.TimePickerDialog
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val clockFormat = DateTimeFormatter.ofPattern("h:mm a")
private const val DEFAULT_STOP_MINUTE = 9 * 60

@Composable
fun SettingsScreen(vm: MainViewModel, nights: List<Night>) {
    val context = LocalContext.current
    val settings = remember { AppSettings(context) }
    var stopAfter by remember { mutableIntStateOf(settings.stopAfterHours) }
    var stopAt by remember { mutableStateOf(settings.stopAtMinute) }
    var detectAfter by remember { mutableIntStateOf(settings.detectAfterMinutes) }
    val message by vm.backupMessage.collectAsStateWithLifecycle()
    val busy by vm.backupRunning.collectAsStateWithLifecycle()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(vm::backUp)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::restore) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingCard("Stop by itself", "In case you forget. Whichever comes first. Applies from the next recording.") {
            Choices(listOf(8, 10, 12, 0), stopAfter, { if (it == 0) "No limit" else "After $it h" }) {
                stopAfter = it
                settings.stopAfterHours = it
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = stopAt != null,
                    onClick = {
                        val start = stopAt ?: DEFAULT_STOP_MINUTE
                        TimePickerDialog(context, { _, hour, minute ->
                            stopAt = hour * 60 + minute
                            settings.stopAtMinute = stopAt
                        }, start / 60, start % 60, false).show()
                    },
                    label = { Text(stopAt?.let { "At ${LocalTime.of(it / 60, it % 60).format(clockFormat)}" } ?: "At a set time") },
                )
                if (stopAt != null) {
                    FilterChip(selected = false, onClick = {
                        stopAt = null
                        settings.stopAtMinute = null
                    }, label = { Text("Clear time") })
                }
            }
        }

        SettingCard("Start detecting", "Waiting skips talk from before you fall asleep, but also anything real in that time.") {
            Choices(listOf(0, 15, 30, 45), detectAfter, { if (it == 0) "Right away" else "After $it min" }) {
                detectAfter = it
                settings.detectAfterMinutes = it
            }
        }

        val size = Formatter.formatShortFileSize(context, nights.sumOf { it.sizeBytes })
        SettingCard(
            "Backup",
            "${countOf(nights.size, "night")}, $size, and your dreams, only on this phone. The backup file is not encrypted, so keep it somewhere private.",
        ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { save.launch("Sleep Sounds ${LocalDate.now()}.zip") },
                    enabled = !busy && nights.isNotEmpty(),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) { Text("Back up") }
                Button(
                    onClick = { open.launch(arrayOf("application/zip", "application/octet-stream")) },
                    enabled = !busy,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) { Text("Restore") }
            }
            message?.let { Text(it) }
        }
    }
}

@Composable
private fun SettingCard(title: String, text: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun Choices(options: List<Int>, selected: Int, label: (Int) -> String, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { FilterChip(selected = selected == it, onClick = { onSelect(it) }, label = { Text(label(it)) }) }
    }
}
