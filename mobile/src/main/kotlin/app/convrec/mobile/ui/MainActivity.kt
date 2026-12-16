package app.convrec.mobile.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import android.content.pm.PackageManager
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import app.convrec.mobile.record.AudioInputs
import app.convrec.mobile.transcribe.ModelDownloader
import app.convrec.mobile.record.PhoneRecorderService
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import app.convrec.mobile.data.SessionRow
import app.convrec.mobile.mood.IssueKind
import app.convrec.mobile.mood.LineReview
import app.convrec.mobile.mood.LineReviewer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.convrec.mobile.data.HrRow
import app.convrec.mobile.mood.Mood
import app.convrec.mobile.mood.MoodReport
import app.convrec.mobile.data.TranscriptLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HrColor = Color(0xFFE57373)
private val HrvColor = Color(0xFF64B5F6)
private val EcgColor = Color(0xFF81C784)
private val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
private val day = SimpleDateFormat("MMM d HH:mm", Locale.getDefault())

class MainActivity : ComponentActivity() {
    private val vm: TimelineViewModel by viewModels()
    private val linkState = mutableStateOf<String?>(null)
    private val linkLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        linkState.value = WatchLink.linkedName(this) ?: "Not linked"
    }

    private fun linkWatch() {
        WatchLink.request(
            this,
            onPending = { linkLauncher.launch(IntentSenderRequest.Builder(it).build()) },
            onDone = { linkState.value = it },
            onError = { linkState.value = "Link failed: $it" },
        )
    }

    private var pendingHeadset: Int? = null
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) PhoneRecorderService.start(this, pendingHeadset)
        else vm.message.value = "Jnana needs microphone permission to record on the phone."
    }

    private fun recordOnPhone(headsetId: Int?) {
        pendingHeadset = headsetId
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            PhoneRecorderService.start(this, headsetId)
        } else micPerm.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onResume() {
        super.onResume()
        vm.refreshWatch()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        linkState.value = WatchLink.linkedName(this)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Screen(vm, linkState.value, ::linkWatch, ::recordOnPhone) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Screen(vm: TimelineViewModel, linked: String?, onLink: () -> Unit, onRecordPhone: (Int?) -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val tl by vm.timeline.collectAsStateWithLifecycle()
    val streaming by vm.streaming.collectAsStateWithLifecycle()
    val status by vm.transcriberStatus.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val playing by vm.player.playing.collectAsStateWithLifecycle()
    val phoneRec by vm.phoneRec.collectAsStateWithLifecycle()
    val watchAvailable by vm.watchAvailable.collectAsStateWithLifecycle()
    val watchStarting by vm.watchStarting.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var dialog by remember { mutableStateOf<List<RecordSource.Headset>?>(null) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    // Show a new recording as soon as it starts.
    LaunchedEffect(phoneRec.startMs) { if (phoneRec.recording) vm.selected.value = phoneRec.startMs }
    // The watch's session row arrives a moment after its stream starts: follow it once it exists.
    val newest = sessions.firstOrNull()
    LaunchedEffect(streaming, newest?.id) { if (streaming && newest != null && newest.endMs == null) vm.selected.value = newest.id }

    fun onRecord() {
        vm.refreshWatch()
        val headsets = AudioInputs.headsets(ctx).map { RecordSource.Headset(it.id, AudioInputs.name(it)) }
        if (!watchAvailable && headsets.isEmpty()) onRecordPhone(null) else dialog = headsets
    }
    dialog?.let { hs ->
        RecordDialog(watchAvailable, hs, vm.watchFeatures, onDismiss = { dialog = null }) { src, features ->
            dialog = null
            when (src) {
                RecordSource.Watch -> vm.startWatch(features)
                RecordSource.PhoneMic -> onRecordPhone(null)
                is RecordSource.Headset -> onRecordPhone(src.id)
            }
        }
    }
    val busy = phoneRec.recording || streaming || watchStarting
    var confirmSession by remember { mutableStateOf<SessionRow?>(null) }
    var confirmLine by remember { mutableStateOf<TranscriptLine?>(null) }
    confirmSession?.let { s ->
        AlertDialog(
            onDismissRequest = { confirmSession = null },
            title = { Text("Delete this recording?") },
            text = { Text("${dayFmt.format(Date(s.startMs))}, ${sessionLabel(s)}\n\nRemoves its audio, transcript and all health data (heart rate, ECG…). This can't be undone.") },
            confirmButton = { TextButton(onClick = { vm.deleteSession(s.id); confirmSession = null }) { Text("Delete", color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { confirmSession = null }) { Text("Cancel") } },
        )
    }
    confirmLine?.let { l ->
        AlertDialog(
            onDismissRequest = { confirmLine = null },
            title = { Text("Delete this line?") },
            text = { Text("\"${l.text.take(160)}\"\n\nRemoves it from the transcript. Its audio is deleted too once no other line uses the same clip. This can't be undone.") },
            confirmButton = { TextButton(onClick = { vm.deleteLine(l); confirmLine = null }) { Text("Delete", color = Color(0xFFFF6B6B)) } },
            dismissButton = { TextButton(onClick = { confirmLine = null }) { Text("Cancel") } },
        )
    }

    LaunchedEffect(sessions) { if (selected == null) vm.selected.value = sessions.firstOrNull()?.id }

    var moodOpen by rememberSaveable { mutableStateOf(false) }
    var healthOpen by rememberSaveable { mutableStateOf(false) }
    var flaggedOnly by rememberSaveable { mutableStateOf(false) }
    var sensitiveOnly by rememberSaveable { mutableStateOf(false) }
    var masked by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // Sections arrive after the transcript; keyed scroll retention would otherwise hide them.
    LaunchedEffect(selected, tl.mood != null, tl.hr.isNotEmpty()) { listState.scrollToItem(0) }
    LaunchedEffect(selected) { vm.player.stop() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (!busy) ExtendedFloatingActionButton(
                onClick = ::onRecord,
                containerColor = Color(0xFFB00020), contentColor = Color.White,
                text = { Text("Record") }, icon = { Text("●", fontSize = 18.sp) },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // Top bar: name, status, and the session picker.
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Jnana", style = MaterialTheme.typography.titleLarge, color = Gold)
                Spacer(Modifier.width(8.dp))
                Text(
                    (if (streaming) "● receiving  " else "") + (if (pending > 0) "queue $pending  " else "") + status,
                    fontSize = 11.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            when {
                phoneRec.recording -> RecordingBar(
                    "Recording · ${phoneRec.source}", phoneRec.startMs,
                    if (phoneRec.speaking) "hearing speech · no health data" else "${phoneRec.segments} speech segments · no health data",
                ) { PhoneRecorderService.stop(ctx) }
                streaming -> RecordingBar("Recording on the watch", sessions.firstOrNull()?.takeIf { it.endMs == null }?.startMs,
                    "audio + chosen health readings", vm::stopWatch)
                watchStarting -> RecordingBar("Starting on the watch…", null, "If the watch asks, tap to start there", null)
            }
            if (model !is ModelDownloader.State.Ready) ModelCard(model, onDownload = vm::downloadModel, onCancel = vm::cancelModel)
            else if (pending > 0) TextButton(onClick = vm::retryWaiting, modifier = Modifier.padding(start = 4.dp)) {
                Text("Retry waiting segments", fontSize = 11.sp)
            }
            if (sessions.isEmpty()) {
                Text("No sessions yet. Tap Record, or start on the watch.", Modifier.padding(12.dp))
                return@Column
            }
            val live = sessions.firstOrNull { it.id == selected }?.let { it.endMs == null && busy } == true
            SessionPicker(sessions, selected, onDelete = if (live) null else { s -> confirmSession = s }) { vm.selected.value = it }

            val reviews = remember(tl) { tl.lines.associate { it.id to LineReviewer.review(it, tl.mood, tl.hr) } }
            val flagged = reviews.values.count { it.flagged }
            val sensitiveLines = reviews.values.filter { it.sensitive }
            val filtering = flaggedOnly || (sensitiveOnly && sensitiveLines.isNotEmpty())
            val shown = remember(tl, flaggedOnly, sensitiveOnly) {
                val lines = when {
                    sensitiveOnly && sensitiveLines.isNotEmpty() -> tl.lines.filter { reviews[it.id]?.sensitive == true }
                    flaggedOnly -> tl.lines.filter { reviews[it.id]?.flagged == true }
                    else -> tl.lines
                }
                (lines.map { it.startMs to (it as Any) } + tl.ecg.map { it.row.startMs to (it as Any) }.takeIf { !filtering }.orEmpty())
                    .sortedBy { it.first }.map { it.second }
            }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tl.mood?.let { r ->
                    item(key = "mood") {
                        Section("Mood", moodOpen, { moodOpen = !moodOpen }, summary = { MoodSummary(r) }) { MoodDetails(r) }
                    }
                }
                if (tl.hr.isNotEmpty() || tl.ecg.isNotEmpty() || tl.skinTemp.isNotEmpty()) {
                    item(key = "health") {
                        Section("Health", healthOpen, { healthOpen = !healthOpen }, summary = {
                            Text(healthSummary(tl), fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }) { HealthDetails(tl) }
                    }
                }
                item(key = "convHeader") {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Conversation", style = MaterialTheme.typography.titleSmall)
                        Text("  ${tl.lines.size} lines · $flagged flagged", fontSize = 12.sp, color = Color.Gray, modifier = Modifier.weight(1f))
                        if (flagged > 0) FilterChip(
                            selected = flaggedOnly, onClick = { flaggedOnly = !flaggedOnly; sensitiveOnly = false },
                            label = { Text("Flagged only", fontSize = 11.sp) },
                        )
                    }
                }
                if (sensitiveLines.isNotEmpty()) item(key = "sensitive") {
                    SensitiveBanner(
                        lines = sensitiveLines.size,
                        kinds = sensitiveLines.flatMap { r -> r.issues.filter { it.kind == IssueKind.SENSITIVE }.flatMap { it.detail.split(", ") } }.distinct(),
                        onlyThese = sensitiveOnly, onOnlyThese = { sensitiveOnly = !sensitiveOnly; flaggedOnly = false },
                        masked = masked, onMask = { masked = !masked },
                    )
                }
                item(key = "hint") { Text("Tap a line to play it · long-press to delete it", fontSize = 11.sp, color = Color.Gray) }
                if (flagged > 0 && !filtering) item(key = "legend") { IssueLegend() }
                items(shown, key = { if (it is EcgStrip) "e${it.row.id}" else "t${(it as TranscriptLine).id}" }) { item ->
                    if (item is EcgStrip) {
                        Text("${clock.format(Date(item.row.startMs))}  ECG taken (${item.contactSec} s), see Health",
                            fontSize = 11.sp, color = EcgColor, modifier = Modifier.padding(vertical = 2.dp))
                        return@items
                    }
                    val line = item as TranscriptLine
                    LineItem(line, reviews[line.id], nearestHr(tl.hr, line.startMs), tl.mood?.moodAt(line.startMs)?.mood, masked,
                        playing = playing == line.id, onPlay = { vm.player.toggle(line) }, onLongPress = { confirmLine = line })
                }
            }
        }
    }
}

private val Gold = Color(0xFFF5A623)
private val dayFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())

private fun localDay(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

/** Calendar for the day (only days with recordings can be picked), then a dropdown for the session. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionPicker(sessions: List<SessionRow>, selected: Long?, onDelete: ((SessionRow) -> Unit)?, onSelect: (Long) -> Unit) {
    val cur = sessions.firstOrNull { it.id == selected } ?: sessions.first()
    val days = remember(sessions) { sessions.map { localDay(it.startMs) }.toSet() }
    val sameDay = sessions.filter { localDay(it.startMs) == localDay(cur.startMs) }
    var calendar by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val idx = sessions.indexOf(cur)

    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // Sessions are newest first: "older" is the next one in the list.
        TinyButton("‹", enabled = idx < sessions.size - 1) { sessions.getOrNull(idx + 1)?.let { onSelect(it.id) } }
        OutlinedButton(onClick = { calendar = true }, contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text("📅 " + dayFmt.format(Date(cur.startMs)), fontSize = 13.sp)
        }
        Spacer(Modifier.width(6.dp))
        Box {
            OutlinedButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(sessionLabel(cur) + if (sameDay.size > 1) "  ▾" else "", fontSize = 13.sp)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                sameDay.forEach { s ->
                    DropdownMenuItem(text = { Text(sessionLabel(s)) }, onClick = { onSelect(s.id); menu = false })
                }
            }
        }
        TinyButton("›", enabled = idx > 0) { sessions.getOrNull(idx - 1)?.let { onSelect(it.id) } }
        Spacer(Modifier.weight(1f))
        // Not while it's still recording.
        if (onDelete != null) TinyButton("🗑") { onDelete(cur) }
    }

    if (calendar) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = localDay(cur.startMs).toEpochDay() * 86_400_000L,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = LocalDate.ofEpochDay(utcTimeMillis / 86_400_000L) in days
                override fun isSelectableYear(year: Int) = days.any { it.year == year }
            },
        )
        DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        val d = LocalDate.ofEpochDay(ms / 86_400_000L)
                        val onDay = sessions.filter { localDay(it.startMs) == d }
                        onDay.firstOrNull()?.let { onSelect(it.id) }
                        if (onDay.size > 1) menu = true
                    }
                    calendar = false
                }) { Text("Open") }
            },
            dismissButton = { TextButton(onClick = { calendar = false }) { Text("Cancel") } },
        ) { DatePicker(state, showModeToggle = false) }
    }
}

@Composable
private fun TinyButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 20.sp, color = if (enabled) Color(0xFFCFBCFF) else Color.DarkGray) }
}

private fun sessionLabel(s: SessionRow): String {
    val mins = s.endMs?.let { ((it - s.startMs) / 60_000).coerceAtLeast(1) }
    val icon = when (s.source) { "Watch" -> "⌚"; "Phone mic" -> "📱"; else -> "🎧" }
    return "$icon " + clockHm.format(Date(s.startMs)) + (mins?.let { " · $it min" } ?: " · live")
}
private val clockHm = SimpleDateFormat("HH:mm", Locale.getDefault())

/** A header that shows a one-line summary when closed and the details when open. */
@Composable
private fun Section(title: String, open: Boolean, onToggle: () -> Unit, summary: @Composable () -> Unit, content: @Composable () -> Unit) {
    Surface(color = Color(0xFF1E1B2E), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.animateContentSize()) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(64.dp))
                Box(Modifier.weight(1f)) { summary() }
                Text(if (open) "▴" else "▾", color = Color.Gray)
            }
            if (open) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { content() }
        }
    }
}

private val MoodOrder = listOf(Mood.CALM, Mood.ENGAGED, Mood.TENSE, Mood.VERY_TENSE, Mood.MOVING)

@Composable
private fun MoodBar(r: MoodReport, modifier: Modifier) {
    Canvas(modifier) {
        var x0 = 0f
        MoodOrder.forEach { m ->
            val w = ((r.shares[m] ?: 0.0) * size.width).toFloat()
            if (w > 0) drawRect(Color(m.argb), Offset(x0, 0f), androidx.compose.ui.geometry.Size(w, size.height))
            x0 += w
        }
    }
}

@Composable
private fun MoodSummary(r: MoodReport) {
    val top = MoodOrder.maxByOrNull { r.shares[it] ?: 0.0 }?.takeIf { (r.shares[it] ?: 0.0) > 0 }
    Row(verticalAlignment = Alignment.CenterVertically) {
        MoodBar(r, Modifier.width(60.dp).height(8.dp))
        Spacer(Modifier.width(8.dp))
        Text(top?.let { "${it.label} ${((r.shares[it] ?: 0.0) * 100).toInt()}%" } ?: "not enough data",
            fontSize = 12.sp, color = top?.let { Color(it.argb) } ?: Color.Gray)
    }
}

/** Practice summary: how the wearer's body reacted, plus speech habits and tips. */
@Composable
private fun MoodDetails(r: MoodReport) {
    MoodBar(r, Modifier.fillMaxWidth().height(12.dp))
    Text(
        MoodOrder.filter { (r.shares[it] ?: 0.0) >= 0.01 }.joinToString("  ") { "${it.label} ${((r.shares[it] ?: 0.0) * 100).toInt()}%" }
            .ifEmpty { "Not enough data yet" },
        fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
    )
    val stats = listOfNotNull(
        r.baseline?.let { "calm HR ${it.hr.toInt()}" + (it.rmssd?.let { v -> " · HRV ${v.toInt()}ms" } ?: "") },
        r.wpm?.let { "${it.toInt()} words/min" },
        r.fillerRate?.let { "fillers ${"%.1f".format(it * 100)}%" },
    )
    if (stats.isNotEmpty()) Text(stats.joinToString("  ·  "), fontSize = 12.sp, color = Color.Gray)
    r.tips.take(4).forEach { Text("• $it", fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)) }
    Text("Based on ${r.basis}. Body signals show arousal, not which emotion; not medical advice.",
        fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(top = 4.dp))
}

private fun healthSummary(tl: Timeline): String = listOfNotNull(
    tl.hr.takeIf { it.isNotEmpty() }?.let { h -> "♥ ${h.map { it.bpm }.average().toInt()} (${h.minOf { it.bpm }}–${h.maxOf { it.bpm }})" },
    tl.hrv.takeIf { it.isNotEmpty() }?.let { v -> "HRV ${v.map { it.second }.average().toInt()} ms" },
    tl.skinTemp.takeIf { it.isNotEmpty() }?.let { t -> "%.1f °C".format(t.map { it.objectC }.average()) },
    tl.ecg.size.takeIf { it > 0 }?.let { "ECG $it" },
).joinToString("  ·  ").ifEmpty { "no body data this session" }

@Composable
private fun HealthDetails(tl: Timeline) {
    Chart(tl, Modifier.fillMaxWidth().height(140.dp).padding(vertical = 4.dp))
    Row {
        Text("— HR (bpm)", color = HrColor, fontSize = 11.sp)
        Spacer(Modifier.width(10.dp))
        Text("— HRV (ms, 60 s)", color = HrvColor, fontSize = 11.sp)
        Spacer(Modifier.width(10.dp))
        Text("▮ ECG", color = EcgColor, fontSize = 11.sp)
        Spacer(Modifier.width(10.dp))
        Text("▁ mood", color = Color.Gray, fontSize = 11.sp)
    }
    if (tl.skinTemp.isNotEmpty()) {
        val t = tl.skinTemp.map { it.objectC }
        Text("Skin temperature %.1f–%.1f °C (%d readings)".format(t.min(), t.max(), t.size), fontSize = 12.sp, color = Color.Gray,
            modifier = Modifier.padding(top = 4.dp))
    }
    tl.ecg.forEach { EcgItem(it, nearestHr(tl.hr, it.row.startMs)) }
}

@Composable
private fun IssueLegend() {
    Text(
        buildAnnotatedString {
            append("Marked: ")
            IssueKind.entries.forEachIndexed { i, k ->
                if (i > 0) append("  ")
                withStyle(SpanStyle(color = Color(k.argb))) { append("▮ ${k.label}") }
            }
        },
        fontSize = 11.sp, color = Color.Gray,
    )
}

/** One spoken line: full width, tinted and annotated where something stood out. */
@Composable
private fun LineItem(line: TranscriptLine, review: LineReview?, bpm: Int?, mood: Mood?, masked: Boolean, playing: Boolean, onPlay: () -> Unit, onLongPress: () -> Unit) {
    val main = review?.main
    val accent = main?.let { Color(it.argb) }
    Row(
        Modifier.fillMaxWidth()
            .background(accent?.copy(alpha = 0.10f) ?: Color.Transparent, RoundedCornerShape(6.dp))
            .then(if (playing) Modifier.border(1.dp, Gold, RoundedCornerShape(6.dp)) else Modifier)
            .combinedClickable(onClick = onPlay, onLongClick = onLongPress)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).heightIn(min = 36.dp).background(accent ?: Color.Transparent))
        Column(Modifier.weight(1f).padding(start = 8.dp, end = 4.dp)) {
            Text(
                buildAnnotatedString {
                    append(clock.format(Date(line.startMs)))
                    bpm?.let { withStyle(SpanStyle(color = HrColor)) { append("  ♥$it") } }
                    mood?.takeIf { it != Mood.UNKNOWN }?.let { withStyle(SpanStyle(color = Color(it.argb))) { append("  ${it.label}") } }
                },
                fontSize = 11.sp, color = Color.Gray, fontFamily = FontFamily.Monospace,
            )
            Text(
                buildAnnotatedString {
                    val secret = review?.marks.orEmpty().filter { it.second == IssueKind.SENSITIVE }.map { it.first }
                    append(if (masked && secret.isNotEmpty()) mask(line.text, secret) else line.text)
                    // Sensitive marks go last so they win where they overlap a filler or repeat mark.
                    review?.marks?.sortedBy { it.second == IssueKind.SENSITIVE }?.forEach { (r, k) ->
                        if (r.last < line.text.length)
                            addStyle(SpanStyle(background = Color(k.argb).copy(alpha = 0.35f), fontWeight = FontWeight.SemiBold), r.first, r.last + 1)
                    }
                },
                fontSize = 16.sp, lineHeight = 22.sp,
            )
            review?.issues?.takeIf { it.isNotEmpty() }?.let { iss ->
                Text(
                    buildAnnotatedString {
                        iss.forEachIndexed { i, it ->
                            if (i > 0) append("   ")
                            withStyle(SpanStyle(color = Color(it.kind.argb), fontWeight = FontWeight.SemiBold)) { append(it.kind.label) }
                            if (it.detail.isNotEmpty() && it.kind == IssueKind.SENSITIVE) append(": ${it.detail}")
                            else if (it.detail.isNotEmpty() && it.kind != IssueKind.STRESS) append(" ${it.detail}")
                            else if (it.kind == IssueKind.STRESS) append(it.detail.substringAfter(":", "").let { d -> if (d.isBlank()) "" else " ·$d" })
                        }
                    },
                    fontSize = 11.sp, color = Color.LightGray, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Surface(
            onClick = onPlay,
            shape = CircleShape,
            color = if (playing) Gold else Color(0xFF2E2A40),
            modifier = Modifier.padding(end = 4.dp).size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(if (playing) "■" else "▶", color = if (playing) Color(0xFF1A1446) else Gold, fontSize = 14.sp)
            }
        }
    }
}

private fun nearestHr(hr: List<HrRow>, t: Long): Int? {
    if (hr.isEmpty()) return null
    var lo = 0; var hi = hr.size - 1
    while (lo < hi) { val m = (lo + hi) / 2; if (hr[m].t < t) lo = m + 1 else hi = m }
    val best = listOfNotNull(hr.getOrNull(lo), hr.getOrNull(lo - 1)).minBy { kotlin.math.abs(it.t - t) }
    return if (kotlin.math.abs(best.t - t) < 10_000) best.bpm else null
}

@Composable
private fun Chart(tl: Timeline, modifier: Modifier) {
    Canvas(modifier) {
        val times = tl.hr.map { it.t } + tl.lines.map { it.startMs } + tl.ecg.flatMap { listOf(it.row.startMs, it.row.endMs) }
        if (times.isEmpty()) return@Canvas
        val t0 = times.min(); val t1 = maxOf(times.max(), t0 + 1)
        fun x(t: Long) = (t - t0).toFloat() / (t1 - t0) * size.width

        // Mood bands along the bottom.
        tl.mood?.windows?.forEach { w ->
            if (w.mood == Mood.UNKNOWN) return@forEach
            drawRect(Color(w.mood.argb).copy(alpha = 0.55f), Offset(x(w.startMs), size.height - 10f),
                androidx.compose.ui.geometry.Size((x(w.endMs) - x(w.startMs)).coerceAtLeast(2f), 10f))
        }
        // ECG spans.
        tl.ecg.forEach { e ->
            drawRect(EcgColor.copy(alpha = 0.18f), Offset(x(e.row.startMs), 0f),
                androidx.compose.ui.geometry.Size((x(e.row.endMs) - x(e.row.startMs)).coerceAtLeast(3f), size.height))
        }
        // Speech markers.
        tl.lines.forEach { l ->
            drawLine(Color.DarkGray, Offset(x(l.startMs), 0f), Offset(x(l.startMs), size.height), strokeWidth = 1f)
        }
        fun series(points: List<Pair<Long, Double>>, lo: Double, hi: Double, color: Color) {
            if (points.size < 2) return
            val p = Path()
            points.forEachIndexed { i, (t, v) ->
                val y = size.height - ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) * size.height
                if (i == 0) p.moveTo(x(t), y) else p.lineTo(x(t), y)
            }
            drawPath(p, color, style = Stroke(width = 3f))
        }
        val hr = tl.hr.map { it.t to it.bpm.toDouble() }
        if (hr.isNotEmpty()) series(hr, hr.minOf { it.second } - 5, hr.maxOf { it.second } + 5, HrColor)
        if (tl.hrv.isNotEmpty()) series(tl.hrv, 0.0, maxOf(80.0, tl.hrv.maxOf { it.second }), HrvColor)
    }
}

@Composable
private fun EcgItem(e: EcgStrip, bpm: Int?) {
    Column(Modifier.fillMaxWidth()) {
        Row {
            Text(clock.format(Date(e.row.startMs)) + "  ", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color.Gray)
            val contact = "${e.contactSec} s contact" + if (e.row.contactMs < 0) " (interrupted)" else ""
            Text("ECG · $contact" + (bpm?.let { " · ♥$it" } ?: ""), color = EcgColor, fontSize = 14.sp)
        }
        e.rows.forEach { (mins, maxs) ->
            // Clip: finger-placement artefacts are far outside the ECG range.
            Canvas(Modifier.fillMaxWidth().height(56.dp).padding(vertical = 2.dp).clipToBounds()) {
                // 1 s grid, like ECG paper.
                for (s in 0..10) {
                    val gx = size.width * s / 10f
                    drawLine(Color(0xFF3A2A2A), Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                }
                fun y(v: Float) = size.height - (v - e.lo) / (e.hi - e.lo) * size.height
                val colW = size.width / mins.size
                var prev: Offset? = null
                for (c in mins.indices) {
                    if (mins[c].isNaN()) { prev = null; continue }
                    val cx = c * colW
                    drawLine(EcgColor, Offset(cx, y(mins[c])), Offset(cx, y(maxs[c])), strokeWidth = 2f)
                    val mid = Offset(cx, y((mins[c] + maxs[c]) / 2))
                    prev?.let { drawLine(EcgColor, it, mid, strokeWidth = 1.5f) }
                    prev = mid
                }
            }
        }
    }
}

/** First run: the speech model isn't in the app, so offer to fetch it (once). */
@Composable
private fun ModelCard(state: ModelDownloader.State, onDownload: (Boolean) -> Unit, onCancel: () -> Unit) {
    Surface(color = Color(0xFF2A2240), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            when (state) {
                is ModelDownloader.State.Downloading -> {
                    Text("Downloading speech model… ${state.percent}%", fontSize = 14.sp)
                    LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    Text("You can keep using Jnana; recordings are transcribed once it's ready.", fontSize = 11.sp, color = Color.Gray)
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
                ModelDownloader.State.Verifying -> Text("Checking the downloaded model…", fontSize = 14.sp)
                else -> {
                    Text("Transcription needs the speech model", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Whisper small.en, 190 MB, downloaded once from Hugging Face. After that everything runs on this phone; " +
                            "your audio never leaves it." + if (state is ModelDownloader.State.Failed) "\nLast try: ${state.reason}." else "",
                        fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 4.dp),
                    )
                    Row {
                        Button(onClick = { onDownload(true) }) { Text("Download on Wi-Fi") }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { onDownload(false) }) { Text("Use mobile data") }
                    }
                }
            }
        }
    }
}

/** Same length as the original, so the highlight ranges still line up. */
private fun mask(text: String, ranges: List<IntRange>): String {
    val c = text.toCharArray()
    ranges.forEach { r -> for (i in r) if (i < c.size && !c[i].isWhitespace()) c[i] = '•' }
    return String(c)
}

/** Warns that the conversation seems to contain private details, and offers to focus on or hide them. */
@Composable
private fun SensitiveBanner(lines: Int, kinds: List<String>, onlyThese: Boolean, onOnlyThese: () -> Unit, masked: Boolean, onMask: () -> Unit) {
    val pink = Color(IssueKind.SENSITIVE.argb)
    Surface(color = pink.copy(alpha = 0.12f), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                "⚠ ${if (lines == 1) "1 line" else "$lines lines"} may contain sensitive information",
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pink,
            )
            Text(kinds.take(6).joinToString(" · "), fontSize = 11.sp, color = Color.LightGray, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = onlyThese, onClick = onOnlyThese, label = { Text("Show only these", fontSize = 11.sp) })
                FilterChip(selected = masked, onClick = onMask, label = { Text(if (masked) "Hidden ••••" else "Hide them", fontSize = 11.sp) })
            }
        }
    }
}
