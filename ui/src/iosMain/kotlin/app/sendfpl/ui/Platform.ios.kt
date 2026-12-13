package app.sendfpl.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import app.sendfpl.ui.resources.Res
import app.sendfpl.ui.resources.about_privacy_body_ios
import app.sendfpl.ui.resources.credential_stored_note_ios
import app.sendfpl.ui.resources.route_skydemon_positions_ios
import app.sendfpl.ui.resources.transfer_unreachable_ios
import org.jetbrains.compose.resources.StringResource
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSNumberFormatterRoundHalfUp
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.languageCode
import platform.Foundation.preferredLanguages

@Composable
internal actual fun platformColorScheme(dark: Boolean): ColorScheme? = null

/** Empty: on iOS each screen that closes draws its own back arrow. */
@Composable
internal actual fun BackHandler(onBack: () -> Unit) {
}

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun plainTextClip(label: String, text: String): ClipEntry = ClipEntry.withPlainText(text)

/**
 * The locale the app writes dates and numbers in: [current], which carries iOS's Region and Number
 * Format settings, in the language [appLocale] gives for [preferred], the first of the phone's
 * languages. iOS gives currentLocale the first language the app has strings for: French on a phone
 * set to German, then French, where the app speaks English.
 */
internal fun appNSLocale(preferred: String?, current: NSLocale): NSLocale {
    val language = appLocale(preferred).substringBefore('-')
    if (current.languageCode == language) return current
    val region = current.countryCode
    return NSLocale(localeIdentifier = if (region == null) language else "${language}_$region")
}

/** [appNSLocale] for this phone. */
internal fun appNSLocale(): NSLocale =
    appNSLocale(NSLocale.preferredLanguages.firstOrNull() as? String, NSLocale.currentLocale)

/** As Java's `%.Nf` writes it, in the app's locale: rounding half up, and no grouping. */
internal actual fun decimal(value: Double, places: Int): String {
    val f = NSNumberFormatter()
    f.numberStyle = NSNumberFormatterDecimalStyle
    f.locale = appNSLocale()
    f.usesGroupingSeparator = false
    f.roundingMode = NSNumberFormatterRoundHalfUp
    f.minimumFractionDigits = places.toULong()
    f.maximumFractionDigits = places.toULong()
    return f.stringFromNumber(NSNumber(double = value)) ?: value.toString()
}

internal actual val privacyBody: StringResource get() = Res.string.about_privacy_body_ios

internal actual val storedCredentialNote: StringResource get() = Res.string.credential_stored_note_ios

internal actual val unreachableMessage: StringResource get() = Res.string.transfer_unreachable_ios

internal actual val skyDemonNote: StringResource get() = Res.string.route_skydemon_positions_ios
