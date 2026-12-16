package app.convrec.mobile.mood

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveScannerTest {
    private fun whats(t: String) = SensitiveScanner.scan(t).joinToString(" | ") { "${t.substring(it.range.first, it.range.last + 1)} => ${it.what}" }

    @Test fun finds() {
        val cases = listOf(
            "My card is 4111 1111 1111 1111 and it expires soon." to "card number",
            "Call me on 555-123-4567 tomorrow." to "phone number",
            "My social security number is 123-45-6789." to "SSN",
            "The password is blue horse 42 okay." to "password",
            "Send it to john.doe@example.com please." to "email",
            "It's jane at gmail dot com." to "email",
            "The code is four one five two seven nine." to "number read out",
            "I live at 221 Baker Street in London." to "street address",
            "What's your date of birth?" to "date of birth",
            "Your verification code is 839201." to "verification code",
        )
        for ((t, want) in cases) {
            val got = whats(t); println("$t\n   -> $got")
            assertTrue("$t -> $got", got.contains(want, ignoreCase = true))
        }
    }

    @Test fun ignoresOrdinaryTalk() {
        val clean = listOf(
            "In 2024 we grew revenue by 15 percent to 1,250,000 dollars.",
            "I worked there for three years and then moved on.",
            "Can you pin this to the top?",
            "Thanks, that was a great question about the project timeline.",
        )
        for (t in clean) assertEquals(t, "", whats(t))
    }
}
