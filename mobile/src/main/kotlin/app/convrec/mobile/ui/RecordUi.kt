package app.convrec.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.convrec.shared.Features
import kotlinx.coroutines.delay

/** Where to record from. */
sealed interface RecordSource {
    data object Watch : RecordSource
    data object PhoneMic : RecordSource
    data class Headset(val id: Int, val name: String) : RecordSource
}

private val HealthOptions = listOf(
    Triple(Features.HEART, "Heart rate & HRV", "Main stress signal"),
    Triple(Features.SKIN_TEMP, "Skin temperature", "Slow; adds a little to the estimate"),
    Triple(Features.MOTION, "Movement", "So walking or gesturing isn't read as stress"),
    Triple(Features.ECG, "ECG button", "On-demand ECG during the session"),
).filter { Features.has(Features.AVAILABLE, it.first) }

@Composable
fun RecordDialog(
    watch: Boolean,
    headsets: List<RecordSource.Headset>,
    watchFeatures: Int,
    onDismiss: () -> Unit,
    onStart: (RecordSource, Int) -> Unit,
) {
    val options = buildList {
        if (watch) add(RecordSource.Watch)
        add(RecordSource.PhoneMic)
        addAll(headsets)
    }
    var choice by remember { mutableStateOf(options.first()) }
    var features by remember { mutableIntStateOf(watchFeatures and Features.AVAILABLE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Record with") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { choice = o }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == o, onClick = { choice = o })
                        Column {
                            Text(
                                when (o) {
                                    RecordSource.Watch -> "⌚  Galaxy Watch"
                                    RecordSource.PhoneMic -> "📱  Phone microphone"
                                    is RecordSource.Headset -> "🎧  ${o.name}"
                                },
                                fontSize = 16.sp,
                            )
                            Text(
                                if (o == RecordSource.Watch) "Audio + the health readings below" else "Audio only, no health readings",
                                fontSize = 12.sp, color = Color.Gray,
                            )
                        }
                    }
                }
                if (choice == RecordSource.Watch) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Health readings", fontWeight = FontWeight.SemiBold)
                    Text("Ticked = on for this session. Defaults: heart rate and movement.", fontSize = 12.sp, color = Color.Gray)
                    HealthOptions.forEach { (flag, label, hint) ->
                        val on = Features.has(features, flag)
                        Row(
                            Modifier.fillMaxWidth().clickable { features = features xor flag },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = on, onCheckedChange = { features = features xor flag })
                            Column {
                                Text(label + if (Features.has(Features.DEFAULT, flag)) "  · default" else "", fontSize = 15.sp)
                                Text(hint, fontSize = 11.sp, color = Color.Gray)
                            }
                        }
                    }
                    Surface(color = Color(0xFF3A2E12), shape = RoundedCornerShape(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Text(
                            "Health readings are recorded only while the watch is worn on your wrist, snug against the skin. " +
                                "The watch opens Jnana and starts recording, with its mic indicator showing. If it asks, tap to start on the watch.",
                            fontSize = 12.sp, color = Color(0xFFFFE08A), modifier = Modifier.padding(10.dp),
                        )
                    }
                } else {
                    Text(
                        "Without the watch there's no heart rate or other health data. The mood summary will use speech only (pace, fillers).",
                        fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = { Button(onClick = { onStart(choice, features) }) { Text("● Start recording") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Red bar shown while anything records: what, how long, and Stop. */
@Composable
fun RecordingBar(label: String, sinceMs: Long?, detail: String, onStop: (() -> Unit)?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sinceMs) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .background(Color(0xFF5A1620), RoundedCornerShape(10.dp)).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("●", color = Color(0xFFFF5252), fontSize = 16.sp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(
                label + (sinceMs?.let { "  " + elapsed(now - it) } ?: ""),
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Default,
            )
            if (detail.isNotEmpty()) Text(detail, fontSize = 11.sp, color = Color(0xFFE0B0B0))
        }
        if (onStop != null) TextButton(onClick = onStop) { Text("■ Stop", color = Color.White) }
    }
}

private fun elapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
