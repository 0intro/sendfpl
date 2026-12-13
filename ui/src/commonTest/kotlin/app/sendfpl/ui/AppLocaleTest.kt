package app.sendfpl.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class AppLocaleTest {

    /** A phone's first language, as Android and iOS give it, and the locale the app speaks. */
    private val cases = listOf(
        "fr-FR" to "fr-FR",
        "fr-CA" to "fr-CA",
        "fr_BE" to "fr-BE",
        "fr" to "fr",
        "de-DE" to "en-DE",
        "lb-LU" to "en-LU",
        "en-FR" to "en-FR",
        "en-US" to "en-US",
        "zh-Hans-CN" to "en-CN",
        "zh-Hant-TW" to "en-TW",
        "es-419" to "en-419",
        "de-DE-u-co-phonebk" to "en-DE",
        "en-u-ca-japanese" to "en",
        "eo-u-mu-celsius" to "en",
        "fr-u-mu-celsius" to "fr",
        "de-1996" to "en",
        "sr-Latn" to "en",
        "" to "en",
        null to "en",
    )

    @Test
    fun `French only on a phone set to French first`() {
        for ((first, want) in cases) assertEquals(want, appLocale(first), "appLocale($first)")
    }
}
