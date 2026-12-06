package app.sendfpl

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

private const val MANIFEST = "src/main/AndroidManifest.xml"
private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val SEND = "android.intent.action.SEND"
private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"

/** Which shares offer the app, read off the manifest. */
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
}
