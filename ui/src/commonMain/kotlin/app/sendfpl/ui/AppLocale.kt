package app.sendfpl.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The locale the app speaks on a phone whose preferred languages start with [first], a BCP 47 tag
 * such as `fr-CA` or an identifier such as `de_DE`: French on a phone set to French first, and
 * English on any other, French second included. Either keeps the phone's region, which sets how
 * dates and numbers are written.
 */
fun appLocale(first: String?): String {
    val subtags = first.orEmpty().split('-', '_')
    val language = if (subtags[0].equals("fr", ignoreCase = true)) "fr" else "en"
    // BCP 47 puts the region right after the language, or after its script.
    val rest = subtags.drop(1)
    val region = rest.drop(if (rest.firstOrNull()?.let(::isScript) == true) 1 else 0).firstOrNull()
        ?.takeIf(::isRegion)
    return if (region == null) language else "$language-${region.uppercase()}"
}

private fun isScript(s: String) = s.length == 4 && s.all { it.isLetter() }

private fun isRegion(s: String) = s.length == 2 && s.all { it.isLetter() } || s.length == 3 && s.all { it.isDigit() }

/**
 * Whether [quantity] takes the singular in [language], one of the app's: 1 alone in English, and 0
 * and 1 in French, by CLDR's rules for whole numbers.
 */
internal fun singular(language: String, quantity: Int): Boolean =
    if (language == "fr") quantity == 0 || quantity == 1 else quantity == 1

/**
 * [one] or [other], filled with [args], as [quantity] takes the singular or the plural in the
 * language the app speaks. Compose's plural strings take the rule of the phone's first language,
 * whichever language's words they show: an iPhone set to Russian first read 71 as singular, and
 * wrote "71 byte".
 */
@Composable
fun quantityString(quantity: Int, one: StringResource, other: StringResource, vararg args: Any): String {
    val language = appLocale(Locale.current.toLanguageTag()).substringBefore('-')
    return stringResource(if (singular(language, quantity)) one else other, *args)
}
