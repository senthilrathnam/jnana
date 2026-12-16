package app.convrec.mobile.mood

import app.convrec.mobile.data.HrRow
import app.convrec.mobile.data.IbiRow
import app.convrec.mobile.data.MotionRow
import app.convrec.mobile.data.SkinTempRow
import app.convrec.mobile.data.TranscriptLine
import app.convrec.shared.Features
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The wearer's state, estimated from body signals relative to their own calm level.
 * Body signals show arousal, not which emotion: excitement and nerves look alike.
 */
enum class Mood(val label: String, val argb: Long) {
    CALM("Calm", 0xFF66BB6A),
    ENGAGED("Engaged", 0xFFFFD54F),
    TENSE("Tense", 0xFFFF8A65),
    VERY_TENSE("Very tense", 0xFFE53935),
    MOVING("Moving", 0xFF90A4AE),
    UNKNOWN("–", 0xFF555555),
}

data class MoodWindow(
    val startMs: Long,
    val endMs: Long,
    val mood: Mood,
    val score: Double,
    val reasons: List<String>,
)

data class Baseline(val hr: Double, val rmssd: Double?)

data class MoodReport(
    val windows: List<MoodWindow>,
    val baseline: Baseline?,
    /** Share of assessed time per mood (Moving included, Unknown excluded). */
    val shares: Map<Mood, Double>,
    val wpm: Double?,
    val fillerRate: Double?,
    val topFillers: List<Pair<String, Int>>,
    val peak: MoodWindow?,
    val peakLine: TranscriptLine?,
    val tips: List<String>,
    /** What the estimate is based on, e.g. "heart rate, HRV, speech". */
    val basis: String,
) {
    fun moodAt(t: Long): MoodWindow? = windows.firstOrNull { t >= it.startMs && t < it.endMs }
}

object MoodAnalyzer {
    private const val WINDOW_MS = 30_000L
    private const val MOVING = 1.0f // m/s² std-dev: beyond gesturing, e.g. walking

    private val FILLERS = listOf("um", "uh", "umm", "uhh", "er", "ah", "hmm", "you know", "i mean", "basically", "literally", "kind of", "sort of")

    fun analyze(
        features: Int,
        startMs: Long,
        endMs: Long,
        hr: List<HrRow>,
        ibi: List<IbiRow>,
        temp: List<SkinTempRow>,
        motion: List<MotionRow>,
        lines: List<TranscriptLine>,
        personal: Baseline?,
    ): MoodReport {
        val cleanIbi = ibi.filter { it.status == 0 && it.ibiMs in 300..2000 }
        val validTemp = temp.filter { it.status == 0 && !it.objectC.isNaN() }
        val useHr = Features.has(features, Features.HEART) && hr.size >= 30
        val sessionBase = if (useHr) calmestMinute(hr, cleanIbi, motion) else null
        // Prefer whichever is calmer: a tense practice run shouldn't become its own yardstick.
        val baseline = listOfNotNull(sessionBase, personal?.takeIf { useHr }).minByOrNull { it.hr }
            ?.let { b -> if (b.rmssd == null) b.copy(rmssd = sessionBase?.rmssd ?: personal?.rmssd) else b }

        val windows = ArrayList<MoodWindow>()
        var t = startMs
        while (t < endMs) {
            val w0 = t; val w1 = minOf(t + WINDOW_MS, endMs)
            windows += window(w0, w1, baseline, hr, cleanIbi, validTemp, motion, lines, features)
            t += WINDOW_MS
        }

        val assessed = windows.filter { it.mood != Mood.UNKNOWN }
        val total = assessed.sumOf { it.endMs - it.startMs }.toDouble()
        val shares = if (total > 0) assessed.groupBy { it.mood }.mapValues { (_, ws) -> ws.sumOf { it.endMs - it.startMs } / total } else emptyMap()

        val (wpm, fillerRate, top) = speechStats(lines)
        val peak = assessed.filter { it.mood != Mood.MOVING }.maxByOrNull { it.score }?.takeIf { it.score >= 0.5 }
        val peakLine = peak?.let { p -> lines.filter { it.endMs > p.startMs && it.startMs < p.endMs }.maxByOrNull { it.text.length } }

        val basis = listOfNotNull(
            "heart rate".takeIf { baseline != null },
            "HRV".takeIf { baseline?.rmssd != null && cleanIbi.size >= 20 },
            "skin temperature".takeIf { Features.has(features, Features.SKIN_TEMP) && validTemp.size >= 3 },
            "speech".takeIf { lines.isNotEmpty() },
        ).joinToString(", ").ifEmpty { "nothing yet" }

        return MoodReport(windows, baseline, shares, wpm, fillerRate, top, peak, peakLine,
            tips(shares, wpm, fillerRate, top, peak, peakLine, baseline != null, features), basis)
    }

    /** The 60 s with the lowest heart rate while still: the session's own calm reference. */
    private fun calmestMinute(hr: List<HrRow>, ibi: List<IbiRow>, motion: List<MotionRow>): Baseline? {
        var best: Pair<Double, Long>? = null
        var lo = 0
        for (hi in hr.indices) {
            while (hr[hi].t - hr[lo].t > 60_000) lo++
            if (hr[hi].t - hr[lo].t < 50_000) continue
            val from = hr[lo].t; val to = hr[hi].t
            if (meanMotion(motion, from, to)?.let { it > MOVING } == true) continue
            val mean = (lo..hi).sumOf { hr[it].bpm.toDouble() } / (hi - lo + 1)
            if (best == null || mean < best.first) best = mean to from
        }
        val (bpm, from) = best ?: return null
        return Baseline(bpm, rmssd(ibi.filter { it.t in from..from + 60_000 }))
    }

    private fun window(
        w0: Long, w1: Long, base: Baseline?, hr: List<HrRow>, ibi: List<IbiRow>,
        temp: List<SkinTempRow>, motion: List<MotionRow>, lines: List<TranscriptLine>, features: Int,
    ): MoodWindow {
        val mid = (w0 + w1) / 2
        val reasons = ArrayList<String>()
        val parts = ArrayList<Pair<Double, Double>>() // (score 0..1, weight)

        val mv = meanMotion(motion, w0, w1)
        if (mv != null && mv > MOVING) return MoodWindow(w0, w1, Mood.MOVING, 0.0, listOf("wrist moving a lot (${"%.1f".format(mv)} m/s²)"))

        if (base != null) {
            val h = hr.filter { it.t in w0 until w1 }.map { it.bpm }
            if (h.size >= 5) {
                val d = h.average() - base.hr
                parts += clamp(d / 25.0) to 0.35
                if (d >= 8) reasons += "heart rate +${d.toInt()} over your calm level"
            }
            val r = rmssd(ibi.filter { it.t in (mid - 30_000)..(mid + 30_000) })
            if (r != null && base.rmssd != null && base.rmssd > 0) {
                val ratio = r / base.rmssd
                parts += clamp((1 - ratio) / 0.6) to 0.35
                if (ratio < 0.8) reasons += "HRV ${((1 - ratio) * 100).toInt()}% lower"
            }
        }
        if (Features.has(features, Features.SKIN_TEMP)) {
            slopePerMin(temp.filter { it.t in (mid - 150_000)..(mid + 150_000) })?.let { s ->
                parts += clamp(-s / 0.25) to 0.10
                if (s <= -0.1) reasons += "skin temperature falling"
            }
        }
        val (wpm, fillers, _) = speechStats(lines.filter { it.startMs < w1 && it.endMs > w0 })
        if (wpm != null) {
            parts += clamp((wpm - 160) / 60.0) to 0.10
            if (wpm > 175) reasons += "fast speech (${wpm.toInt()} wpm)"
        }
        if (fillers != null) {
            parts += clamp(fillers / 0.06) to 0.10
            if (fillers > 0.04) reasons += "many filler words"
        }
        if (parts.isEmpty()) return MoodWindow(w0, w1, Mood.UNKNOWN, 0.0, emptyList())
        val score = parts.sumOf { it.first * it.second } / parts.sumOf { it.second }
        val mood = when {
            score < 0.25 -> Mood.CALM
            score < 0.5 -> Mood.ENGAGED
            score < 0.75 -> Mood.TENSE
            else -> Mood.VERY_TENSE
        }
        return MoodWindow(w0, w1, mood, score, reasons)
    }

    private fun speechStats(lines: List<TranscriptLine>): Triple<Double?, Double?, List<Pair<String, Int>>> {
        val spokenMs = lines.sumOf { (it.endMs - it.startMs).coerceAtLeast(0) }
        val text = lines.joinToString(" ") { it.text.lowercase() }
        val words = Regex("[a-z']+").findAll(text).count()
        if (words < 8 || spokenMs < 3_000) return Triple(null, null, emptyList())
        val counts = FILLERS.associateWith { f -> Regex("\\b${Regex.escape(f)}\\b").findAll(text).count() }.filterValues { it > 0 }
        return Triple(words / (spokenMs / 60_000.0), counts.values.sum().toDouble() / words,
            counts.entries.sortedByDescending { it.value }.map { it.key to it.value })
    }

    private fun tips(
        shares: Map<Mood, Double>, wpm: Double?, fillerRate: Double?, top: List<Pair<String, Int>>,
        peak: MoodWindow?, peakLine: TranscriptLine?, hasBody: Boolean, features: Int,
    ): List<String> = buildList {
        val tense = (shares[Mood.TENSE] ?: 0.0) + (shares[Mood.VERY_TENSE] ?: 0.0)
        val calm = shares[Mood.CALM] ?: 0.0
        if (hasBody && tense >= 0.3) add("You were tense for ${(tense * 100).toInt()}% of the session. A minute of slow breathing (in 4 s, out 6 s) before you start helps.")
        else if (hasBody && calm >= 0.6) add("You stayed composed for ${(calm * 100).toInt()}% of the session.")
        if (peak != null && peakLine != null) add("Tension peaked while you said: \"${peakLine.text.take(90)}\". Practise that answer again.")
        if (wpm != null && wpm > 170) add("You spoke fast (${wpm.toInt()} words/min). Aim for 130–160 and pause after key points.")
        if (wpm != null && wpm < 105) add("Your pace was slow (${wpm.toInt()} words/min). Try tightening your answers.")
        if (fillerRate != null && fillerRate > 0.03 && top.isNotEmpty())
            add("Filler words: " + top.take(3).joinToString { "\"${it.first}\" ×${it.second}" } + ". Swap them for a short silent pause.")
        if ((shares[Mood.MOVING] ?: 0.0) > 0.2) add("You moved a lot; those stretches were left out of the estimate.")
        if (!hasBody) add(if (Features.has(features, Features.HEART)) "Not enough heart-rate data yet for a body-based estimate." else "This estimate uses speech only. Record with the watch (HR on) to add how your body reacted.")
    }

    private fun meanMotion(m: List<MotionRow>, from: Long, to: Long): Double? =
        m.filter { it.t in from..to }.map { it.level.toDouble() }.takeIf { it.isNotEmpty() }?.average()

    fun rmssd(ibis: List<IbiRow>): Double? {
        var sum = 0.0; var n = 0
        for (k in 1 until ibis.size) {
            val d = (ibis[k].ibiMs - ibis[k - 1].ibiMs).toDouble()
            if (abs(d) < 200) { sum += d * d; n++ }
        }
        return if (n >= 10) sqrt(sum / n) else null
    }

    /** Least-squares slope in °C per minute, or null with fewer than 3 points. */
    private fun slopePerMin(t: List<SkinTempRow>): Double? {
        if (t.size < 3) return null
        val xs = t.map { (it.t - t[0].t) / 60_000.0 }; val ys = t.map { it.objectC.toDouble() }
        val mx = xs.average(); val my = ys.average()
        val den = xs.sumOf { (it - mx) * (it - mx) }
        return if (den == 0.0) null else xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / den
    }

    private fun clamp(v: Double) = v.coerceIn(0.0, 1.0)
}
