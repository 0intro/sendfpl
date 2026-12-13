package app.sendfpl.ui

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
