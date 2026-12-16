package app.convrec.mobile.mood

import app.convrec.mobile.data.HrRow
import app.convrec.mobile.data.TranscriptLine

enum class IssueKind(val label: String, val argb: Long) {
    SENSITIVE("Sensitive", 0xFFF06292),
    STRESS("Tense", 0xFFFF8A65),
    FILLERS("Fillers", 0xFFFFD54F),
    REPEAT("Repetition", 0xFFBA68C8),
    FAST("Fast", 0xFF4FC3F7),
    SLOW("Slow", 0xFF90A4AE),
}

data class Issue(val kind: IssueKind, val detail: String)

/** What stood out in one transcript line, and which characters to mark. */
data class LineReview(
    val issues: List<Issue>,
    val marks: List<Pair<IntRange, IssueKind>>,
) {
    val flagged get() = issues.isNotEmpty()
    val main get() = issues.firstOrNull()?.kind
    val sensitive get() = issues.any { it.kind == IssueKind.SENSITIVE }
}

object LineReviewer {
    private val FILLER = Regex(
        "\\b(u+m+|u+h+|e+r+m*|a+h+|h+m+|you know|i mean|basically|literally|kind of|sort of)\\b",
        RegexOption.IGNORE_CASE,
    )
    // "I I", "the, the", "we we we": a stumble.
    private val REPEAT = Regex("\\b([\\w']+)(?:[\\s,.-]+\\1\\b)+", RegexOption.IGNORE_CASE)
    private val WORD = Regex("[A-Za-z']+")

    fun review(line: TranscriptLine, report: MoodReport?, hr: List<HrRow>): LineReview {
        val issues = ArrayList<Issue>()
        val marks = ArrayList<Pair<IntRange, IssueKind>>()
        val text = line.text

        // Private information first: it matters more than delivery.
        val secrets = SensitiveScanner.scan(text)
        if (secrets.isNotEmpty()) {
            issues += Issue(IssueKind.SENSITIVE, secrets.flatMap { it.what.split(", ") }.distinct().joinToString(", "))
            secrets.forEach { marks += it.range to IssueKind.SENSITIVE }
        }

        // Body: the mood window this line falls in, plus heart rate while saying it.
        val mid = (line.startMs + line.endMs) / 2
        val w = report?.moodAt(mid)
        val base = report?.baseline?.hr
        val lineHr = hr.filter { it.t in (line.startMs - 3_000)..(line.endMs + 3_000) }.map { it.bpm }
        val rise = if (base != null && lineHr.isNotEmpty()) lineHr.average() - base else null
        val tense = w?.mood == Mood.TENSE || w?.mood == Mood.VERY_TENSE || (rise != null && rise >= 12)
        if (tense) {
            val why = buildList {
                if (rise != null && rise >= 5) add("heart rate +${rise.toInt()}")
                w?.reasons?.filterNot { it.startsWith("heart rate") }?.take(1)?.let { addAll(it) }
            }
            issues += Issue(IssueKind.STRESS, (w?.mood?.takeIf { it != Mood.CALM && it != Mood.ENGAGED }?.label ?: "Tense") +
                (if (why.isNotEmpty()) ": " + why.joinToString(", ") else ""))
        }

        val fillers = FILLER.findAll(text).toList()
        if (fillers.isNotEmpty()) {
            issues += Issue(IssueKind.FILLERS, fillers.groupingBy { it.value.lowercase() }.eachCount()
                .entries.joinToString { (k, v) -> if (v > 1) "\"$k\" ×$v" else "\"$k\"" })
            fillers.forEach { marks += it.range to IssueKind.FILLERS }
        }

        val repeats = REPEAT.findAll(text).filterNot { it.groupValues[1].lowercase() in setOf("very", "no", "yes", "bye", "ha") }.toList()
        if (repeats.isNotEmpty()) {
            issues += Issue(IssueKind.REPEAT, repeats.joinToString { "\"${it.value}\"" })
            repeats.forEach { marks += it.range to IssueKind.REPEAT }
        }

        val words = WORD.findAll(text).count()
        val durMs = line.endMs - line.startMs
        if (words >= 6 && durMs >= 2_500) {
            val wpm = words / (durMs / 60_000.0)
            if (wpm > 200) issues += Issue(IssueKind.FAST, "${wpm.toInt()} words/min")
            else if (wpm < 80) issues += Issue(IssueKind.SLOW, "${wpm.toInt()} words/min, hesitant")
        }
        return LineReview(issues, marks)
    }
}
