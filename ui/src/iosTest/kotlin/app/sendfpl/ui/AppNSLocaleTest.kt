package app.sendfpl.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localeIdentifier
import platform.Foundation.timeZoneWithName

/** 2026-12-13 at noon UTC, in seconds since 1970. */
private const val DECEMBER_13 = 1_797_163_200.0

class AppNSLocaleTest {

    /** The phone's first language, iOS's currentLocale, and the locale the app writes in. */
    private val cases = listOf(
        Triple("de-DE", "fr_DE", "en_DE"),
        Triple("en-GB", "en_DE", "en_DE"),
        Triple("fr-CA", "fr_US", "fr_US"),
        Triple("fr-FR", "fr_FR", "fr_FR"),
        Triple("ru-RU", "en_RU", "en_RU"),
        Triple("de", "fr", "en"),
    )

    @Test
    fun `dates and numbers take the app's language and iOS's region`() {
        for ((preferred, current, want) in cases) {
            val got = appNSLocale(preferred, NSLocale(localeIdentifier = current)).localeIdentifier
            assertEquals(want, got, "$preferred under $current")
        }
    }

    /** iOS's currentLocale wrote this date "13 déc." on a phone set to German, then French. */
    @Test
    fun `a date reads in English on a phone set to German then French`() {
        val f = NSDateFormatter()
        f.locale = appNSLocale("de-DE", NSLocale(localeIdentifier = "fr_DE"))
        f.timeZone = NSTimeZone.timeZoneWithName("UTC")!!
        f.setLocalizedDateFormatFromTemplate("dMMM")
        val text = f.stringFromDate(NSDate.dateWithTimeIntervalSince1970(DECEMBER_13))
        assertTrue("Dec" in text, text)
    }
}
