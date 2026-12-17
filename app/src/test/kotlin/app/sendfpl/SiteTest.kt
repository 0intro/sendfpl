package app.sendfpl

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SITE = "../www"

/**
 * What a browser fetches for a file of the site, each pattern capturing the address: an image or a
 * script, a stylesheet a page links, an image an SVG drawing holds, a file a stylesheet names.
 */
private val LOADS = listOf(
    Regex("""\ssrc="([^"]*)""""),
    Regex("""<link rel="stylesheet" href="([^"]*)""""),
    Regex("""<image\s[^>]*href="([^"]*)""""),
    Regex("""url\(\s*['"]?([^'")\s#][^'")\s]*)"""),
)

/**
 * The site says the app talks to nothing, and loads nothing from elsewhere either: its pages, its
 * stylesheet and its drawings fetch files of www/ alone, which pages.yml publishes with them.
 */
class SiteTest {

    @Test
    fun `the site loads only its own files`() {
        val kinds = setOf("html", "css", "svg")
        val files = File(SITE).listFiles { f -> f.extension in kinds }.orEmpty()
        assertTrue("no page under $SITE", files.any { it.extension == "html" })
        for (file in files) {
            val text = file.readText()
            for (path in LOADS.flatMap { it.findAll(text) }.map { it.groupValues[1] }) {
                val name = file.name
                val local = ':' !in path && !path.startsWith("//")
                assertTrue("$name loads $path from elsewhere", local)
                assertTrue("$name loads $path, no file of the site", File(SITE, path).isFile)
            }
        }
    }

    /** AltStore lays a screenshot out by the size the source gives, so it is the file's own. */
    @Test
    fun `the AltStore source names files of the site, its screenshots by their sizes`() {
        val source = File(SITE, "altstore.json").readText()
        for (m in Regex("""https://sendfpl\.net/([^"\\\s]+)""").findAll(source)) {
            val path = m.groupValues[1]
            assertTrue("altstore.json names $path, no file of the site", File(SITE, path).isFile)
        }
        val shots = Regex(""""imageURL": "https://sendfpl\.net/(.*)",\s*"width": (\d+),\s*"height": (\d+)""")
            .findAll(source).map { it.destructured }.toList()
        assertTrue("no screenshot in altstore.json", shots.isNotEmpty())
        for ((path, width, height) in shots) {
            // A PNG's width and height are two 32-bit integers, 16 bytes in.
            val size = ByteBuffer.wrap(File(SITE, path).readBytes(), 16, 8)
            assertEquals(path, "$width by $height", "${size.int} by ${size.int}")
        }
    }
}
