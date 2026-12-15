package app.sendfpl

import java.io.File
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
}
