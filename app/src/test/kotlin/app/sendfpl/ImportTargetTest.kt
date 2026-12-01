package app.sendfpl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportTargetTest {

    @Test
    fun `picks gpx over fpl`() {
        val uris = listOf(
            "uri1" to "route.fpl",
            "uri2" to "route.gpx"
        )
        assertEquals("uri2", pickBestRouteFile(uris))
    }

    @Test
    fun `picks fpl_xml over fpl`() {
        val uris = listOf(
            "uri1" to "route.fpl",
            "uri2" to "route.fpl.xml"
        )
        assertEquals("uri2", pickBestRouteFile(uris))
    }

    @Test
    fun `ignores unsupported extensions`() {
        val uris = listOf(
            "uri1" to "route.pdf",
            "uri2" to "route.jpg"
        )
        assertNull(pickBestRouteFile(uris))
    }

    @Test
    fun `respects preference order`() {
        val uris = listOf(
            "uri1" to "route.kml",
            "uri2" to "route.flightplan",
            "uri3" to "route.gfp",
            "uri4" to "route.pln",
        )
        assertEquals("uri4", pickBestRouteFile(uris))
    }
}
