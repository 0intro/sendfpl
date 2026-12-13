package app.sendfpl

import app.sendfpl.route.RouteImporter
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

private const val MANIFEST = "src/main/AndroidManifest.xml"
private const val INFO_PLIST = "../ios/SendFPL/Info.plist"
private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val SEND = "android.intent.action.SEND"
private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
private const val VIEW = "android.intent.action.VIEW"
private const val BROWSABLE = "android.intent.category.BROWSABLE"

/** Which shares offer the app, read off the manifest and the iPhone app's Info.plist. */
class ManifestTest {

    private val filters: List<Element> = run {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        factory.newDocumentBuilder().parse(File(MANIFEST)).documentElement.elements("intent-filter")
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The MIME types of the filters on [action]. */
    private fun types(action: String): List<String> =
        filters.filter { f ->
            f.elements("action").any { it.getAttributeNS(ANDROID_NS, "name") == action }
        }.flatMap { f -> f.elements("data").map { it.getAttributeNS(ANDROID_NS, "mimeType") } }

    @Test
    fun `SkyDemon's Share offers the app`() {
        assertTrue("application/skydemonflightplan" in types(SEND_MULTIPLE))
    }

    /**
     * A wildcard type would offer the app for a whole class of shares: photos, contacts or PDFs.
     */
    @Test
    fun `no share filter names a wildcard type`() {
        for (action in listOf(SEND, SEND_MULTIPLE)) {
            for (type in types(action)) assertFalse("$action takes $type", '*' in type)
        }
    }

    /**
     * A share of text files of two kinds takes the text wildcard, which matches any text type
     * here.
     */
    @Test
    fun `a share of several files takes no text type`() {
        for (type in types(SEND_MULTIPLE)) assertFalse(type, type.startsWith("text/"))
    }

    /** The iPhone app's Info.plist: its top dictionary's values by key. */
    private val plist: Map<String, Element> = run {
        val factory = DocumentBuilderFactory.newInstance().apply {
            // The DOCTYPE names Apple's DTD by URL, which the parser would otherwise fetch.
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        dict(factory.newDocumentBuilder().parse(File(INFO_PLIST)).documentElement.children().single())
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    /** A plist dictionary's values by key. */
    private fun dict(e: Element): Map<String, Element> =
        e.children().chunked(2).associate { (key, value) -> key.textContent to value }

    /** A plist array's strings. */
    private fun strings(e: Element?): List<String> = e?.children()?.map { it.textContent }.orEmpty()

    /** The file name extensions of each type the iPhone app imports, by identifier. */
    private val imported: Map<String, List<String>> =
        plist["UTImportedTypeDeclarations"]?.children().orEmpty().map(::dict).associate { d ->
            d.getValue("UTTypeIdentifier").textContent to
                strings(d["UTTypeTagSpecification"]?.let(::dict)?.get("public.filename-extension"))
        }

    /** The types the iPhone app's document types open. */
    private val opened: List<String> = plist["CFBundleDocumentTypes"]?.children().orEmpty()
        .flatMap { strings(dict(it)["LSItemContentTypes"]) }

    /** A sendfpl: link opens either app, from another app or a web page. */
    @Test
    fun `both apps open a sendfpl link`() {
        fun Element.names(tag: String) = elements(tag).map { it.getAttributeNS(ANDROID_NS, "name") }
        val android = filters.filter { VIEW in it.names("action") && BROWSABLE in it.names("category") }
            .flatMap { f -> f.elements("data").map { it.getAttributeNS(ANDROID_NS, "scheme") } }
        assertTrue("$MANIFEST opens no sendfpl: link", "sendfpl" in android)
        val ios = plist["CFBundleURLTypes"]?.children().orEmpty().flatMap { strings(dict(it)["CFBundleURLSchemes"]) }
        assertTrue("$INFO_PLIST opens no sendfpl: link", "sendfpl" in ios)
    }

    /** Both apps open the same route files, each in a format the importer knows by its name. */
    @Test
    fun `both apps open the same route files`() {
        val android = filters.flatMap { f -> f.elements("data").map { it.getAttributeNS(ANDROID_NS, "pathPattern") } }
            .filter { it.isNotEmpty() }
            .map { it.substringAfterLast('.').lowercase() }
            .toSet()
        val ios = opened.flatMap { imported[it].orEmpty() }.toSet()
        assertEquals("the extensions of $MANIFEST and $INFO_PLIST", android, ios)
        for (ext in android) assertEquals(".$ext", RouteImporter.extension("route.$ext"))
    }

    /** Files' Open With lists only the apps that open a file where it lies. */
    @Test
    fun `the iPhone app opens files in place`() {
        assertEquals("true", plist["LSSupportsOpeningDocumentsInPlace"]?.tagName)
    }

    /** Each type the iPhone app opens is one it imports, so it resolves where no other app names it. */
    @Test
    fun `the iPhone app imports each type it opens`() {
        assertTrue(opened.isNotEmpty())
        for (type in opened) assertTrue("$INFO_PLIST opens $type, which it does not import", type in imported)
    }

    /**
     * iOS gives a file name extension one type, the same for every app. A type of the app's own for
     * `.gpx` would hide `.gpx` files from the apps that open `com.topografix.gpx`, SkyDemon among
     * them, so for a format other apps open, the app opens and imports the name they use: for
     * SkyDemon's `.flightplan`, the one SkyDemon exports, under which SkyDemon's share offers apps
     * its route.
     */
    @Test
    fun `the iPhone app names a shared format as other apps do`() {
        val shared = mapOf(
            "fpl" to "com.garmin.fpl",
            "gpx" to "com.topografix.gpx",
            "kml" to "com.google.earth.kml",
            "pln" to "com.microsoft.flightsimulator.pln",
            "flightplan" to "aero.skydemon.flightplanfile",
        )
        for ((ext, type) in shared) {
            assertEquals("$INFO_PLIST's types for .$ext", setOf(type), imported.filterValues { ext in it }.keys)
            assertTrue("$INFO_PLIST opens no $type", type in opened)
        }
    }
}
