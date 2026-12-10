package app.sendfpl.route

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Which files of several shared at once are read, best first, and the route they make. */
class ShareTest {

    /** What SkyDemon's Share sends, in its order. */
    private val skyDemon = listOf(
        "EDFC - EDDW.flightplan", "EDFC - EDDW.gpx", "EDFC - EDDW.kml", "EDFC - EDDW.fpl",
        "EDFC - EDDW.gfp", "Pilot Log.html", "Pilot Log.csv", "NOTAM Briefing.html",
        "Weather Briefing.html", "Weight and Balance Calculations.html",
    )

    @Test
    fun `a share reads its route files best first`() {
        val cases = listOf(
            skyDemon to listOf(3, 1, 0, 4, 2),
            listOf("X.GPX", "x.kml") to listOf(0, 1),
            listOf("notes.html", "x.kml") to listOf(1),
            listOf("route.fpl.html", "x.kml") to listOf(1),
            listOf(null, "x.kml") to listOf(1),
            listOf("b.gpx", "a.fpl", "c.fpl") to listOf(1, 2, 0),
        )
        for ((names, want) in cases) assertEquals(want, RouteImporter.routeFiles(names), "$names")
    }

    /** The first is then sniffed or refused, as a single file is. */
    @Test
    fun `a share with no route file reads its first`() {
        assertEquals(listOf(0), RouteImporter.routeFiles(listOf("a.pdf", "b.jpg")))
        assertEquals(listOf(0), RouteImporter.routeFiles(listOf(null)))
    }

    @Test
    fun `an empty share reads nothing`() {
        assertEquals(emptyList(), RouteImporter.routeFiles(emptyList()))
    }

    /** A Garmin flight plan as SkyDemon writes one: each point's identifier, type and position. */
    private fun skyDemonFpl(
        routeName: String,
        vararg points: Triple<String, String, String>,
    ): ByteArray {
        val table = points.joinToString("") { (id, type, at) ->
            val (lat, lon) = at.split(",")
            "<waypoint><identifier>$id</identifier><type>$type</type><country-code />" +
                "<lat>$lat</lat><lon>$lon</lon></waypoint>"
        }
        val route = points.joinToString("") { (id, type, _) ->
            "<route-point><waypoint-identifier>$id</waypoint-identifier>" +
                "<waypoint-type>$type</waypoint-type><waypoint-country-code /></route-point>"
        }
        val doc = "<flight-plan xmlns=\"http://www8.garmin.com/xmlschemas/FlightPlan/v1\">" +
            "<waypoint-table>$table</waypoint-table>" +
            "<route><route-name>$routeName</route-name>$route</route></flight-plan>"
        return doc.encodeToByteArray()
    }

    /**
     * Between two fields with no ICAO code, with a third as the alternate, SkyDemon's `.fpl` gives
     * three user waypoints after `ZZZZ ZZZZ`, which nothing tells apart. The `.gfp` beside it in
     * SkyDemon's share lists the route's points without the alternate.
     */
    @Test
    fun `a share's gfp sets aside the alternate its fpl cannot tell`() {
        val fpl = skyDemonFpl(
            "ZZZZ ZZZZ",
            Triple("FERMEDESBO1", "USER WAYPOINT", "48.763828,2.671739"),
            Triple("MLN", "VOR", "48.455776,2.813292"),
            Triple("PRESAUBOIS2", "USER WAYPOINT", "48.700000,2.900000"),
            Triple("CHAMPDUMOU3", "USER WAYPOINT", "48.650000,2.950000"),
        )
        val gfp = "FPN/RI:F:N48458E002403:F:MLN,N48273E002488:F:N48420E002540".encodeToByteArray()
        val native = "<DivelementsFlightPlanner />".encodeToByteArray()
        val share = listOf("p.flightplan" to native, "p.fpl" to fpl, "p.gfp" to gfp)
        val route = RouteImporter.importShare(share)
        assertEquals(listOf("FERME,N48458E002403", "MLN", "PRESA,N48420E002540"), route.identifiers)
        assertNull(route.arrival)

        // Alone, or with no `.flightplan` to say the share is SkyDemon's, the `.fpl` keeps it.
        assertEquals(4, RouteImporter.importShare(listOf("p.fpl" to fpl)).identifiers.size)
        val unmarked = listOf("p.fpl" to fpl, "p.gfp" to gfp)
        assertEquals(4, RouteImporter.importShare(unmarked).identifiers.size)
    }

    /**
     * Only a route SkyDemon's own `.flightplan` gave is marked: read alone, or after the share's
     * better files failed.
     */
    @Test
    fun `a route from SkyDemon's flightplan is marked`() {
        val native = routeFile("skydemon.flightplan")
        val fpl = routeFile("skydemon.fpl")
        val broken = "<flight-plan><route></route></flight-plan>".encodeToByteArray()
        val gpx = "<gpx><rte><rtept lat=\"48.82\" lon=\"2.62\" />" +
            "<rtept lat=\"48.84\" lon=\"3.01\" /></rte></gpx>"
        val cases = listOf(
            listOf("p.flightplan" to native) to true,
            listOf(null to native) to true,
            listOf("p.flightplan" to native, "p.fpl" to fpl) to false,
            listOf("p.flightplan" to native, "p.fpl" to broken) to true,
            listOf("p.gpx" to gpx.encodeToByteArray()) to false,
        )
        for ((share, want) in cases) {
            val route = RouteImporter.importShare(share)
            assertEquals(want, route.fromSkyDemonFlightplan, "${share.map { it.first }}")
        }
        assertFalse(RouteParser.parse("N48493E002374 N48502E003009").fromSkyDemonFlightplan)
    }

    /** A share reads on past a file that fails, and refuses with the best file's reason. */
    @Test
    fun `a share reads the next file when one fails`() {
        val broken = "<flight-plan><route></route></flight-plan>".encodeToByteArray()
        val gfp = "FPN/RI:F:LFPL:F:LFPK".encodeToByteArray()
        val route = RouteImporter.importShare(listOf("p.gfp" to gfp, "p.fpl" to broken))
        assertEquals(listOf("LFPL", "LFPK"), route.identifiers)

        val empty = "<gpx />".encodeToByteArray()
        val refusal = runCatching {
            RouteImporter.importShare(listOf("p.gpx" to empty, "p.fpl" to broken))
        }.exceptionOrNull()
        assertEquals("flight plan has fewer than two route points", refusal?.message)
    }
}
