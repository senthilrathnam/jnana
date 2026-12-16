package app.convrec.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.convrec.mobile.App
import app.convrec.mobile.record.PhoneRecorderService
import app.convrec.mobile.record.WatchControl
import app.convrec.shared.Features
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import app.convrec.mobile.data.EcgRow
import app.convrec.mobile.data.HrRow
import app.convrec.mobile.data.IbiRow
import app.convrec.mobile.data.MotionRow
import app.convrec.mobile.data.SkinTempRow
import app.convrec.mobile.mood.Baseline
import app.convrec.mobile.mood.MoodAnalyzer
import app.convrec.mobile.mood.MoodReport
import app.convrec.mobile.data.SessionRow
import app.convrec.mobile.data.TranscriptLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sqrt

data class Timeline(
    val lines: List<TranscriptLine> = emptyList(),
    val hr: List<HrRow> = emptyList(),
    val hrv: List<Pair<Long, Double>> = emptyList(), // (t, RMSSD ms), rolling 60 s
    val ecg: List<EcgStrip> = emptyList(),
    val mood: MoodReport? = null,
    val features: Int = 0,
    val skinTemp: List<SkinTempRow> = emptyList(),
)

/**
 * An ECG ready to draw as clinical-style 10 s rows. Each row is reduced to
 * min/max per column so drawing is cheap; lo/hi is the shared mV range.
 */
class EcgStrip(
    val row: EcgRow,
    val rows: List<Pair<FloatArray, FloatArray>>,
    val lo: Float,
    val hi: Float,
    /** Measured from the samples' lead-off flags (500 Hz), so it's right for old recordings too. */
    val contactSec: Int,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TimelineViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    private val dao = app.db.dao()

    val sessions: StateFlow<List<SessionRow>> = dao.sessions().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val selected = MutableStateFlow<Long?>(null)
    val streaming = app.ingestor.streaming
    val transcriberStatus = app.transcriber.status
    val pending = dao.pendingCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val modelDir: String get() = app.transcriber.modelDir.absolutePath
    val model = app.models.state
    fun downloadModel(wifiOnly: Boolean) = app.models.start(wifiOnly)
    fun cancelModel() = app.models.cancel()

    // ---- Recording from the phone app ----
    val phoneRec = PhoneRecorderService.state
    val watchAvailable = MutableStateFlow(false)
    /** Set while we wait for the watch to start after asking it to (cleared by its stream or a timeout). */
    val watchStarting = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)
    private val recPrefs = application.getSharedPreferences("record", android.content.Context.MODE_PRIVATE)
    var watchFeatures: Int
        get() = recPrefs.getInt("watch_features", Features.DEFAULT)
        set(v) = recPrefs.edit().putInt("watch_features", v).apply()

    fun refreshWatch() = viewModelScope.launch { watchAvailable.value = WatchControl.watch(app) != null }

    fun startWatch(features: Int) = viewModelScope.launch {
        watchFeatures = features
        watchStarting.value = true
        if (!WatchControl.start(app, features)) {
            watchStarting.value = false
            message.value = "Couldn't reach the watch. Is it connected to this phone?"
            return@launch
        }
        val started = withTimeoutOrNull(45_000) { streaming.first { it } } != null
        watchStarting.value = false
        if (!started) message.value = "The watch didn't start. If it shows \"Record with Jnana?\", tap it."
    }

    fun stopWatch() = viewModelScope.launch {
        if (!WatchControl.stop(app)) message.value = "Couldn't reach the watch: stop it there."
    }

    val timeline: StateFlow<Timeline> = selected.flatMapLatest { sid ->
        if (sid == null) flowOf(Timeline())
        else {
            val bio = combine(dao.hr(sid), dao.ibi(sid), dao.skinTemp(sid), dao.motion(sid)) { h, i, t, m -> Bio(h.filter { it.bpm > 0 }, i, t, m) }
            combine(dao.lines(sid), bio, ecgStrips(sid), dao.session(sid)) { l, b, e, s ->
                val start = s?.startMs ?: sid
                val end = s?.endMs ?: maxOf(start + 1, b.hr.lastOrNull()?.t ?: 0L, l.lastOrNull()?.endMs ?: 0L)
                val features = s?.features ?: 0
                val report = MoodAnalyzer.analyze(features, start, end, b.hr, b.ibi, b.temp, b.motion, l, personalBaseline())
                if (s?.endMs != null) learnBaseline(sid, report)
                Timeline(l, b.hr, rollingRmssd(b.ibi), e, report, features, b.temp.filter { it.status == 0 && !it.objectC.isNaN() })
            }.flowOn(Dispatchers.Default)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Timeline())

    fun retryWaiting() = app.transcriber.retryWaiting()

    val player = LinePlayer(dao, viewModelScope)

    /** Deletes a whole recording: audio, ECG files, transcript and all health data. */
    fun deleteSession(sid: Long) = viewModelScope.launch {
        player.stop()
        selected.value = sessions.value.firstOrNull { it.id != sid }?.id
        withContext(Dispatchers.IO) {
            app.ingestor.markDeleted(sid) // keep the stored position: leftovers from the watch are acked, not re-stored
            dao.deleteSessionData(sid)
            File(app.filesDir, "sessions/$sid").deleteRecursively()
        }
        message.value = "Recording deleted"
    }

    /** Deletes one transcript line; once no line of its audio segment is left, the audio goes too. */
    fun deleteLine(line: TranscriptLine) = viewModelScope.launch {
        player.stop()
        val audioGone = withContext(Dispatchers.IO) {
            dao.deleteLine(line.id)
            if (dao.linesInSegment(line.segmentRowId) > 0) return@withContext false
            dao.segment(line.segmentRowId)?.let { File(it.path).delete(); dao.deleteSegment(it.rowId) }
            true
        }
        message.value = if (audioGone) "Line and its audio deleted" else "Line deleted (its audio clip is shared with nearby lines)"
    }

    override fun onCleared() = player.stop()

    private class Bio(val hr: List<HrRow>, val ibi: List<IbiRow>, val temp: List<SkinTempRow>, val motion: List<MotionRow>)

    // Personal calm reference, nudged by each finished session's calmest minute.
    private val basePrefs = application.getSharedPreferences("mood_baseline", android.content.Context.MODE_PRIVATE)

    private fun personalBaseline(): Baseline? {
        val hr = basePrefs.getFloat("hr", 0f)
        if (hr <= 0f) return null
        val r = basePrefs.getFloat("rmssd", 0f)
        return Baseline(hr.toDouble(), r.takeIf { it > 0f }?.toDouble())
    }

    private fun learnBaseline(sid: Long, report: MoodReport) {
        val b = report.baseline ?: return
        val seen = basePrefs.getStringSet("sessions", emptySet())!!
        if (sid.toString() in seen) return
        val old = personalBaseline()
        val hr = old?.let { 0.8 * it.hr + 0.2 * b.hr } ?: b.hr
        val r = when {
            b.rmssd == null -> old?.rmssd
            old?.rmssd == null -> b.rmssd
            else -> 0.8 * old.rmssd + 0.2 * b.rmssd
        }
        basePrefs.edit().putFloat("hr", hr.toFloat()).putFloat("rmssd", (r ?: 0.0).toFloat())
            .putStringSet("sessions", seen + sid.toString()).apply()
    }

    private val stripCache = ConcurrentHashMap<Long, EcgStrip>()

    private fun ecgStrips(sid: Long) = dao.ecg(sid)
        .map { rows -> rows.mapNotNull { r -> stripCache[r.id] ?: loadStrip(r)?.also { stripCache[r.id] = it } } }
        .flowOn(Dispatchers.IO)

    companion object {
        private const val ROW_SAMPLES = 500 * 10   // 10 s per row at 500 Hz
        private const val COLUMNS = 600
        private const val BASELINE_WINDOW = 200 // 0.4 s at 500 Hz

        fun removeBaseline(x: FloatArray, w: Int): FloatArray {
            val cs = DoubleArray(x.size + 1)
            for (i in x.indices) cs[i + 1] = cs[i] + x[i]
            return FloatArray(x.size) { i ->
                val a = maxOf(0, i - w / 2); val b = minOf(x.size, i + w / 2)
                (x[i] - (cs[b] - cs[a]) / (b - a)).toFloat()
            }
        }

        fun loadStrip(r: EcgRow): EcgStrip? {
            val all = FloatArray(r.samples)
            val contact = BooleanArray(r.samples)
            var n = 0
            try {
                DataInputStream(BufferedInputStream(File(r.path).inputStream())).use { inp ->
                    while (n < all.size) {
                        inp.readLong(); all[n] = inp.readFloat(); contact[n] = inp.readByte().toInt() == 0; n++
                    }
                }
            } catch (_: EOFException) {
            } catch (_: java.io.IOException) { return null }
            // Show only the part with the finger on the electrode, unless there is barely any.
            val withContact = (0 until n).filter { contact[it] && !all[it].isNaN() }
            val idx = if (withContact.size >= 500) withContact else (0 until n).filter { !all[it].isNaN() }
            if (idx.isEmpty()) return null
            val raw = FloatArray(idx.size) { all[idx[it]] }
            // The sensor has a large DC offset (~180 mV) and slow drift: subtract a 0.4 s
            // centred moving mean so the strip shows the ECG itself.
            val v = removeBaseline(raw, BASELINE_WINDOW)
            val sorted = v.sortedArray()
            val lo = sorted[(sorted.size * 0.01).toInt()]
            val hi = sorted[(sorted.size * 0.99).toInt().coerceAtMost(sorted.size - 1)]
            val pad = (hi - lo).coerceAtLeast(0.2f) * 0.15f
            val rows = (v.indices step ROW_SAMPLES).map { start ->
                val end = minOf(start + ROW_SAMPLES, v.size)
                val mins = FloatArray(COLUMNS) { Float.NaN }
                val maxs = FloatArray(COLUMNS) { Float.NaN }
                for (i in start until end) {
                    val c = ((i - start).toLong() * COLUMNS / ROW_SAMPLES).toInt()
                    if (mins[c].isNaN() || v[i] < mins[c]) mins[c] = v[i]
                    if (maxs[c].isNaN() || v[i] > maxs[c]) maxs[c] = v[i]
                }
                mins to maxs
            }
            return EcgStrip(r, rows, lo - pad, hi + pad, withContact.size / 500)
        }

        /** RMSSD over clean IBIs (status 0, 300–2000 ms, successive diff < 200 ms). */
        fun rmssd(ibis: List<IbiRow>): Double? {
            val clean = ibis.filter { it.status == 0 && it.ibiMs in 300..2000 }
            var sum = 0.0; var n = 0
            for (k in 1 until clean.size) {
                val d = (clean[k].ibiMs - clean[k - 1].ibiMs).toDouble()
                if (abs(d) < 200) { sum += d * d; n++ }
            }
            return if (n >= 10) sqrt(sum / n) else null
        }

        fun rollingRmssd(ibis: List<IbiRow>, windowMs: Long = 60_000, stepMs: Long = 10_000): List<Pair<Long, Double>> {
            if (ibis.isEmpty()) return emptyList()
            val out = ArrayList<Pair<Long, Double>>()
            var t = ibis.first().t + windowMs
            var lo = 0
            while (t <= ibis.last().t + stepMs) {
                while (lo < ibis.size && ibis[lo].t < t - windowMs) lo++
                var hi = lo
                while (hi < ibis.size && ibis[hi].t <= t) hi++
                rmssd(ibis.subList(lo, hi))?.let { out += t to it }
                t += stepMs
            }
            return out
        }
    }
}
