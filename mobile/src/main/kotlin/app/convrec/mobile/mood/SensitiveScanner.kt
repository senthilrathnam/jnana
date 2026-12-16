package app.convrec.mobile.mood

/**
 * Finds things in a transcript line that you probably wouldn't want to share: card and
 * account numbers, ID numbers, passwords and codes, email addresses, phone numbers and
 * street addresses. Works on what Whisper writes, so it also catches numbers read out as
 * words ("four one five ..."). Runs on the phone only. It is a pattern match, so it can
 * miss things and can flag harmless ones.
 */
object SensitiveScanner {

    data class Hit(val range: IntRange, val what: String)

    private val I = RegexOption.IGNORE_CASE
    private const val DIGIT_WORD = "zero|oh|one|two|three|four|five|six|seven|eight|nine"

    // 6+ digits, optionally split by spaces or dashes: 4111 1111 1111 1111, 555-123-4567, 123-45-6789
    private val DIGITS = Regex("(?<![\\d.,$])\\d(?:[ -]?\\d){5,}(?![\\d.,]\\d)")
    // A number read out digit by digit: "four one five, five five five ..."
    private val SPOKEN_DIGITS = Regex("\\b(?:$DIGIT_WORD)(?:[\\s,-]+(?:(?:double|triple)[\\s-]+)?(?:$DIGIT_WORD)){5,}\\b", I)
    private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
    private val SPOKEN_EMAIL = Regex("\\b[\\w.]+ at [\\w]+(?: dot [\\w]+)*? dot (?:com|org|net|edu|gov|io|co|in|uk|ca|au)\\b", I)
    private val SECRET = Regex(
        "\\b(?:pass ?words?|pass ?codes?|pin (?:number|code|is)|my pin|security code|cvv|cvc|" +
            "verification code|confirmation code|one[- ]time (?:code|password|pin)|otp|" +
            "user ?name is|login (?:is|details)|secret (?:key|question|answer)|api key|" +
            "mother'?s maiden name|recovery (?:code|phrase)|seed phrase)\\b",
        I,
    )
    private val IDENTITY = Regex(
        "\\b(?:social security(?: number)?|ssn|account number|routing number|sort code|iban|swift code|" +
            "(?:credit|debit) card(?: number)?|card number|bank account|expir(?:y|ation) date|" +
            "driver'?s licen[cs]e(?: number)?|passport number|tax (?:id|file number)|national insurance|" +
            "aadhaar|pan card|date of birth|birth ?date|medicare number|insurance (?:id|number)|" +
            "member id|policy number|medical record(?: number)?|patient id)\\b",
        I,
    )
    private val ADDRESS = Regex(
        "\\b\\d{1,6}\\s+(?:[A-Za-z]+\\s+){1,3}(?:street|st|avenue|ave|road|rd|drive|dr|lane|ln|boulevard|blvd|" +
            "court|ct|way|place|pl|terrace|circle|parkway|highway|hwy)\\b\\.?",
        I,
    )
    // After a password/code keyword, also mark what follows ("... is blue horse 42").
    private val VALUE_AFTER = Regex("^\\s*(?:is|was|:|=)?\\s*((?:[\\w@#$%&*!.-]+\\s*){1,4})", I)

    fun scan(text: String): List<Hit> {
        val hits = ArrayList<Hit>()

        DIGITS.findAll(text).forEach { m ->
            val d = m.value.filter(Char::isDigit)
            val what = when {
                d.length in 13..19 && luhn(d) -> "card number"
                Regex("\\d{3}-\\d{2}-\\d{4}").matches(m.value) -> "ID number (SSN?)"
                d.length == 10 || (d.length == 11 && d[0] == '1') -> "phone number"
                else -> "long number (account/ID?)"
            }
            hits += Hit(m.range, what)
        }
        SPOKEN_DIGITS.findAll(text).forEach { hits += Hit(it.range, "number read out") }
        EMAIL.findAll(text).forEach { hits += Hit(it.range, "email address") }
        SPOKEN_EMAIL.findAll(text).forEach { hits += Hit(it.range, "email address") }
        ADDRESS.findAll(text).forEach { hits += Hit(it.range, "street address") }
        IDENTITY.findAll(text).forEach { hits += Hit(it.range, it.value.lowercase()) }
        SECRET.findAll(text).forEach { m ->
            var end = m.range.last
            VALUE_AFTER.find(text.substring(m.range.last + 1))?.groups?.get(1)?.let { g ->
                if (g.value.isNotBlank()) end = m.range.last + 1 + g.range.last
            }
            hits += Hit(m.range.first..end, m.value.lowercase().replace(Regex("\\s+(is|details)$"), ""))
        }
        return merge(hits)
    }

    /** Overlapping hits become one mark, keeping every reason. */
    private fun merge(hits: List<Hit>): List<Hit> {
        if (hits.size < 2) return hits
        val out = ArrayList<Hit>()
        for (h in hits.sortedBy { it.range.first }) {
            val last = out.lastOrNull()
            if (last != null && h.range.first <= last.range.last + 1) {
                val whats = (last.what.split(", ") + h.what).distinct().joinToString(", ")
                out[out.size - 1] = Hit(last.range.first..maxOf(last.range.last, h.range.last), whats)
            } else out += h
        }
        return out
    }

    private fun luhn(d: String): Boolean {
        var sum = 0
        d.reversed().forEachIndexed { i, c ->
            var n = c - '0'
            if (i % 2 == 1) { n *= 2; if (n > 9) n -= 9 }
            sum += n
        }
        return sum % 10 == 0
    }
}
