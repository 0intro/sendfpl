package app.sendfpl

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

private const val DEFAULT_STRINGS = "../ui/src/commonMain/composeResources/values/strings.xml"
private const val FRENCH_STRINGS = "../ui/src/commonMain/composeResources/values-fr/strings.xml"
private const val ENGLISH_LISTING = "src/main/play/listings/en-US/full-description.txt"
private const val FRENCH_LISTING = "src/main/play/listings/fr-FR/full-description.txt"
private const val ENGLISH_HELP = "../www/help.html"
private const val FRENCH_HELP = "../www/aide.html"
private const val ALTSTORE_SOURCE = "../www/altstore.json"

/** One value the app fills in: a `%1$s` or `%1$d` in a string, a `<var>` on a page. */
private const val VALUE = "%s"

/** The Kotlin sources that name strings, and the phones that show what each names. */
private val SOURCES = listOf(
    "../ui/src/commonMain/kotlin" to setOf("Android", "iOS"),
    "../ui/src/androidMain/kotlin" to setOf("Android"),
    "src/main/kotlin" to setOf("Android"),
    "../ui/src/iosMain/kotlin" to setOf("iOS"),
)

/**
 * The translations, checked as data for what no compiler sees: a format specifier that differs
 * between two languages, which shows the raw specifier, or the wrong argument, in only one of them.
 */
class StringsTest {

    private val defaults = load(DEFAULT_STRINGS)
    private val french = load(FRENCH_STRINGS)

    private fun read(path: String) = File(path).readText()

    /** [text] with its character references read: decimal ones, and `&lt;`, `&gt;` and `&amp;`. */
    private fun decode(text: String) =
        text.replace(Regex("&#(\\d+);")) { Char(it.groupValues[1].toInt()).toString() }
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /**
     * Prose with its markup gone, its references read and its line breaks folded, as a reader
     * sees it.
     */
    private fun plain(text: String) =
        decode(text.replace(Regex("<[^>]+>|\\*\\*"), "")).replace(Regex("\\s+"), " ")

    /** [text] as a page quotes it, with [VALUE] for each value the app fills in. */
    private fun shown(text: String) = text.replace(Regex("""%\d+\$[sd]"""), VALUE)

    /** The app's words [page] quotes, each a `<b class="app">`, with [VALUE] for each `<var>`. */
    private fun quoted(page: String): List<String> =
        Regex("""<b class="app">(.*?)</b>""", RegexOption.DOT_MATCHES_ALL).findAll(page)
            .map { plain(it.groupValues[1].replace(Regex("<var>.*?</var>"), VALUE)) }
            .toList()

    /** The AltStore source's texts under [key], each a line of the file. */
    private fun altstore(key: String): List<String> =
        Regex("""^ *"$key": "(.*)",?$""", RegexOption.MULTILINE).findAll(read(ALTSTORE_SOURCE))
            .map { it.groupValues[1].replace("\\n", "\n").replace("\\\"", "\"") }
            .toList()

    /** The phones that show each string, from the sources that name it. */
    private val platforms: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        for ((dir, phones) in SOURCES) {
            for (file in File(dir).walk().filter { it.extension == "kt" }) {
                for (use in Regex("""Res\.(?:string|plurals)\.(\w+)""").findAll(file.readText())) {
                    getOrPut(use.groupValues[1]) { mutableSetOf() } += phones
                }
            }
        }
    }

    /** Every `%n$c` in a resource, as the set of position and conversion pairs it uses. */
    private fun specifiers(text: String): Set<String> =
        Regex("""%(\d+\$)?[a-zA-Z]""").findAll(text).map { it.value }.toSet()

    private fun load(path: String): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
        val out = mutableMapOf<String, List<String>>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            val name = e.getAttribute("name").takeIf { it.isNotEmpty() } ?: continue
            out[name] = when (e.tagName) {
                "string" -> listOf(e.textContent)
                "plurals" -> {
                    val items = e.getElementsByTagName("item")
                    (0 until items.length).map { items.item(it).textContent }
                }
                else -> continue
            }
        }
        return out
    }

    @Test
    fun `every translated string uses the same format specifiers as the default`() {
        for ((name, texts) in french) {
            val want = defaults[name] ?: continue
            val wanted = want.flatMap { specifiers(it) }.toSet()
            for (text in texts) {
                assertEquals(
                    "$name: French uses different format specifiers from the default",
                    wanted,
                    specifiers(text),
                )
            }
        }
    }

    /** Nothing is left untranslated by accident. `app_name`, the product name, is the exception. */
    @Test
    fun `every string the default file declares is translated`() {
        val untranslated = setOf("app_name")
        assertEquals(emptySet<String>(), defaults.keys - french.keys - untranslated)
    }

    /** French counts bytes in octets, so a size limit reads ko and Mo. */
    @Test
    fun `sizes are in the reader's units`() {
        assertEquals(listOf("%1\$d kB"), defaults["size_kilobytes"])
        assertEquals(listOf("%1\$d MB"), defaults["size_megabytes"])
        assertEquals(listOf("%1\$d ko"), french["size_kilobytes"])
        assertEquals(listOf("%1\$d Mo"), french["size_megabytes"])
    }

    /**
     * What the panel shows is quoted in its own English in every language, or a pilot goes looking
     * for a key that does not exist: a GPS 175's advisory and its Preview key, a GTN's MSG and New
     * FPL, a G1000 NXi's pop-up, ENT and Preview softkey, and the menu path to Flight Plan Import,
     * which the GPS 175 and the GTNs share, with the G1000 NXi's page beside it.
     */
    @Test
    fun `the panel's own words stay in English`() {
        for (table in listOf(defaults, french)) {
            val gps = table.getValue("outcome_sent_detail").single()
            assertTrue(gps, "1 new imported flight plan available for preview" in gps)
            assertTrue(gps, "Preview " in gps)
            val gtn = table.getValue("outcome_sent_detail_gtn").single()
            assertTrue(gtn, "MSG" in gtn && "New FPL" in gtn)
            val nxi = table.getValue("outcome_sent_detail_nxi").single()
            assertTrue(nxi, "1 PENDING FLIGHT PLAN" in nxi && "ENT" in nxi && "Preview" in nxi)
            for (name in listOf("transfer_refused", "devices_empty", "devices_empty_ios")) {
                val text = table.getValue(name).single()
                assertTrue(text, "Home → System → Connext Setup" in text)
                // The NXi's page, beside the path the GPS 175 and the GTNs share.
                assertTrue(text, "G1000 NXi" in text && "MFD" in text && "AUX" in text)
                assertTrue(text, Regex("Connext Setup").findAll(text).count() >= 2)
            }
            assertTrue("Flight Plan Import" in table.getValue("transfer_refused").single())
        }
    }

    /**
     * Each platform's own verb for pairing: associer in Android's French settings, jumeler in
     * iOS's, and appairer in neither. A string both phones show says both verbs or neither.
     */
    @Test
    fun `French pairs as each platform does`() {
        for ((name, texts) in french) {
            val phones = platforms[name].orEmpty()
            for (text in texts) {
                val android = "associ" in text.lowercase()
                val ios = "jumel" in text.lowercase()
                if ("Android" !in phones) assertFalse("$name, shown on iOS alone: $text", android)
                if ("iOS" !in phones) assertFalse("$name, shown on Android alone: $text", ios)
                if (phones.size == 2) assertEquals("$name, shown on both: $text", android, ios)
            }
        }
        val texts = french.values.flatten() + read(FRENCH_LISTING) + plain(read(FRENCH_HELP))
        for (text in texts) assertFalse(text, "appair" in text.lowercase())
    }

    /**
     * The safety statement says the same wherever a pilot reads it: the About page, README.md,
     * the home page, the help page and the store listings in English, the About page, the help
     * page and the listings in French.
     */
    @Test
    fun `the safety statement is the same everywhere`() {
        val english = defaults.getValue("about_responsibility_body").single()
        for (path in listOf("../README.md", "../www/index.html", ENGLISH_HELP, ENGLISH_LISTING)) {
            assertTrue(path, english in plain(read(path)))
        }
        assertTrue(ALTSTORE_SOURCE, altstore("en").any { english in plain(it) })
        val inFrench = french.getValue("about_responsibility_body").single()
        for (path in listOf(FRENCH_HELP, FRENCH_LISTING)) {
            assertTrue(path, inFrench in plain(read(path)))
        }
        assertTrue(ALTSTORE_SOURCE, altstore("fr").any { inFrench in plain(it) })
    }

    /**
     * AltStore shows a phone the text of the first of its languages that the source has, and the
     * plain field when the source has none of them. So each text is there in English as well as in
     * French: a phone set to English, then French, would read the French otherwise.
     */
    @Test
    fun `the AltStore source gives each text in English and in French`() {
        val texts = listOf("subtitle", "localizedDescription", "title", "caption").flatMap(::altstore)
        assertTrue("no text in $ALTSTORE_SOURCE", texts.isNotEmpty())
        assertEquals(texts.sorted(), altstore("en").sorted())
        assertEquals(texts.size, altstore("fr").size)
    }

    /**
     * French puts a no-break space before a colon, a semicolon and a question mark, and a narrow
     * one inside guillemets, as the strings file's header says, so a line never starts with one.
     * Left out: `!`, which route_help quotes as a character to type, and a colon opening a wire
     * tag such as `:AA:`.
     */
    @Test
    fun `French punctuation is spaced as French typography asks`() {
        val listing = listOf(FRENCH_LISTING, "src/main/play/listings/fr-FR/short-description.txt",
            "src/main/play/release-notes/fr-FR/default.txt").map(::read)
        // A breaking space before the mark, a wider space inside guillemets, or none at all.
        val wrong = Regex(
            " [:;?](?=[\\s\\u00a0\\u202f]|$)|[ \\u00a0]»|«[ \\u00a0]|" +
                "[\\p{L}\\p{N})\\]][:;?](?=\\s|$)",
        )
        for (text in french.values.flatten() + listing + altstore("fr") + plain(read(FRENCH_HELP))) {
            assertFalse(text, wrong.containsMatchIn(text))
        }
    }

    /**
     * Compose resources show a string as it is written, so an apostrophe or a quote escaped as
     * Android resources escape them would reach the screen with its backslash.
     */
    @Test
    fun `no string carries a backslash escape`() {
        for ((label, path) in listOf("default" to DEFAULT_STRINGS, "French" to FRENCH_STRINGS)) {
            for (escape in listOf("\\'", "\\\"")) {
                assertFalse("$label strings hold $escape", escape in read(path))
            }
        }
    }

    /**
     * Compose resources substitute `%1$s` and `%1$d` alone, convert `\n`, `\t`, `\uXXXX` and `\\`
     * alone, and keep white space as written. So in both languages every `%` begins a positional
     * `s` or `d`, every backslash one of those escapes, and a value holds no line break and no run
     * of spaces, which Android folded to one.
     */
    @Test
    fun `every string is one Compose shows as written`() {
        val percent = Regex("""%(?!\d+\$[ds])""")
        val escape = Regex("""\\([nt\\]|u[0-9A-Fa-f]{4})""")
        for ((label, strings) in listOf("default" to defaults, "French" to french)) {
            for ((name, texts) in strings) {
                for (text in texts) {
                    val what = "$label $name"
                    assertFalse("$what: a % Compose leaves as it is", percent.containsMatchIn(text))
                    assertFalse("$what: a backslash Compose shows", '\\' in text.replace(escape, ""))
                    assertFalse("$what: a line break", '\n' in text)
                    assertFalse("$what: a run of spaces", "  " in text)
                }
            }
        }
    }

    /**
     * No em dash and no en dash in either language, in the strings the application ships or in
     * the pages of its site. Written as escapes, so that this file does not match a grep for them.
     * A page names `&lt;`, `&gt;` and `&amp;` alone, the references decode reads, so every dash
     * shows.
     */
    @Test
    fun `no dash but the plain hyphen`() {
        val forbidden = setOf('\u2014', '\u2013')
        for ((label, table) in listOf("default" to defaults, "French" to french)) {
            for ((name, texts) in table) {
                for (text in texts) {
                    assertTrue(
                        "$label $name holds an em or en dash: $text",
                        text.none { it in forbidden },
                    )
                }
            }
        }
        val pages = File("../www").listFiles { f -> f.extension == "html" }.orEmpty()
        assertTrue("no page under ../www", pages.isNotEmpty())
        for (page in pages) {
            val html = page.readText()
            assertFalse("$page writes a reference decode does not read",
                Regex("&(?!#\\d+;|lt;|gt;|amp;)").containsMatchIn(html))
            assertTrue("$page holds an em or en dash", decode(html).none { it in forbidden })
        }
        assertTrue("$ALTSTORE_SOURCE holds an em or en dash", read(ALTSTORE_SOURCE).none { it in forbidden })
    }

    /**
     * About links to the help page in its own language: each strings.xml names a page under www/,
     * on the site the store listing gives as the app's website, written in that language.
     */
    @Test
    fun `About links each language to its own help page`() {
        val site = read("src/main/play/contact-website.txt").trim().removePrefix("https://")
        for ((lang, table) in listOf("en" to defaults, "fr" to french)) {
            val address = table.getValue("about_help_address").single()
            assertTrue("$address is off $site", address.startsWith(site))
            val page = read("../www/" + address.removePrefix(site))
            assertTrue("$address is no page in $lang", "<html lang=\"$lang\">" in page)
        }
    }

    /**
     * Every label of the app a help page quotes, marked `<b class="app">`, is a string of the app
     * in the page's language, so a reworded button is caught here rather than by a pilot looking
     * for it. A `<var>` stands for a value the app fills in.
     */
    @Test
    fun `the help pages quote the app's own words`() {
        for ((path, table) in listOf(ENGLISH_HELP to defaults, FRENCH_HELP to french)) {
            val strings = table.values.flatten().map(::shown).toSet()
            val labels = quoted(read(path))
            assertTrue("$path marks none of the app's words", labels.isNotEmpty())
            for (label in labels) {
                assertTrue("$path quotes \"$label\", no string of the app", label in strings)
            }
        }
    }
}
