package app.sendfpl.route

import app.sendfpl.cxp.Coordinate
import app.sendfpl.cxp.Profiles
import app.sendfpl.cxp.ROUTE_PREFIX
import app.sendfpl.cxp.UserWaypoint
import app.sendfpl.cxp.Waypoint
import app.sendfpl.cxp.formatLatLon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Routes SkyDemon exported. Unlike the SD-VFR set, which types all its points `USER WAYPOINT`,
 * they reach a database point, a NAVAID, an airway intersection and a VFR reporting point. They
 * also cover a `.fpl` whose intersections carry no identifier, an alternate appended after the
 * destination, and a route between two unlicensed strips with no ICAO code at either end. The
 * files built here take the shape of SkyDemon 4.3.4's.
 */
class SkyDemonTest {

    private fun fixture(name: String): ByteArray = routeFile(name)

    /** The wire form of a position is thirteen characters beginning with a hemisphere. */
    private fun isPosition(s: String) = s.length == 13 && (s[0] == 'N' || s[0] == 'S')

    /**
     * Where each point of [route] goes, in the wire form, read off the points themselves: the
     * route box shows a database point by its name and keeps its position aside.
     */
    private fun positions(route: ParsedRoute): List<String?> = buildList {
        route.departure?.let { add(it.at?.ident) }
        for (element in route.enroute) {
            add(
                when (element) {
                    is Coordinate -> element.ident
                    is Waypoint -> element.at?.ident
                    is UserWaypoint -> formatLatLon(element.lat, element.lon)
                    else -> null
                }
            )
        }
        route.arrival?.let { add(it.at?.ident) }
    }

    // The same navigation, EDFC to EDDW with EDWH as the alternate, exported by SkyDemon 3.16.x
    // both ways. Fourteen points in each once the alternate is set aside.
    private val nativePositions = listOf(
        "N49563E009038", "N49586E009031", "N50166E008509", "N50381E008492", "N50495E008531",
        "N51028E008575", "N51067E008586", "N51189E009028", "N51303E009067", "N51531E009116",
        "N52223E009054", "N52463E008473", "N52578E008472", "N53028E008472",
    )

    @Test
    fun `the native format is a route of bare positions`() {
        val route = RouteImporter.import("x.flightplan", fixture("skydemon.flightplan"))
        assertEquals(nativePositions, route.identifiers)
        assertTrue(route.enroute.all { it is Coordinate })
        assertTrue(route.fromSkyDemonFlightplan)
        // No aerodrome at either end, because the file names none. There is nothing to promote.
        assertNull(route.departure)
        assertNull(route.arrival)
        assertEquals(
            ROUTE_PREFIX + nativePositions.joinToString("") { ":F:$it" },
            route.render(Profiles.GTN),
        )
        // A GPS 175 is sent each under a name, which keeps it in the plan.
        assertEquals(
            ROUTE_PREFIX + nativePositions.withIndex().joinToString("") { (i, p) -> ":F:WPT${i + 1},$p" },
            route.render(Profiles.GPS175),
        )
    }

    @Test
    fun `the alternate is a sibling of the legs and not one of them`() {
        // The file carries EDWH as `<Alternate To="N530408.65 E0081848.55" />`. A fifteenth point
        // here would be a flight to Oldenburg-Hatten.
        val route = RouteImporter.import("x.flightplan", fixture("skydemon.flightplan"))
        assertEquals(14, route.identifiers.size)
        assertTrue(route.identifiers.none { it == "N53041E008188" })
    }

    @Test
    fun `one navigation exported two ways agrees about every position`() {
        val native = RouteImporter.import("x.flightplan", fixture("skydemon.flightplan"))
        val garmin = RouteImporter.import("x.fpl", fixture("skydemon.fpl"))
        assertEquals(native.identifiers.size, garmin.identifiers.size, "point count")

        // The two files cannot agree about identifiers, because the native format has none to
        // agree with. What they can agree about is where the aircraft goes, and since a point the
        // `.fpl` names travels with the position it gives, that is every point of it.
        val garminPositions = positions(garmin)
        native.identifiers.zip(garminPositions).forEachIndexed { i, (position, garminPosition) ->
            assertTrue(isPosition(position), "point $i of the native file is $position")
            assertEquals(position, garminPosition, "point $i")
        }

        // And the four the `.fpl` did name keep their names, so "agree at every point" covers the
        // named ones as well as the nameless.
        assertEquals(
            listOf("EDFC", "MTR", "WRB", "EDDW"),
            garmin.identifiers.filterNot(::isPosition),
        )

        // Nothing in it is a user waypoint, so the two models are sent the same points: a GPS 175
        // names the positions, which a GTN is sent bare, and its string read back is the GTN's.
        assertEquals(
            garmin.render(Profiles.GTN),
            Gfp.parse(garmin.render(Profiles.GPS175)).render(Profiles.GTN),
        )
    }

    @Test
    fun `the GPX says what kind of point each one is`() {
        // A circuit from EBGB, and the one fixture that reaches every kind of point at once.
        val route = RouteImporter.import("x.GPX", fixture("skydemon-circuit.GPX"))
        assertEquals(
            listOf(
                // An aerodrome, from <sym>EBGB</sym> rather than from its name. The position the
                // file gives it goes out with it, and the box shows the name.
                "EBGB",
                // User waypoints, their "WP - " prefix stripped so the five characters are spent
                // on the name rather than on the marker.
                "KAPEL,N51011E004222", "BUGGE,N51000E004129",
                // A VOR, whose <name> is "Nicky" and whose <sym> is what the database calls it,
                // sent with the position the file gives it, which tells it from another NIK.
                "NIK",
                // A reporting point with <sym>D</sym> and an empty <name>. SkyDemon gives it no
                // name and no navigator database holds it, so it is a name with its position,
                // as the reporting points below are.
                "D,N51172E004140",
                // Belgian VFR reporting points, whose names are identifiers but which SkyDemon
                // gives no <sym>, so they travel as a name with a position.
                "KALLO,N51152E004169", "PORTA,N51138E004265", "ALBER,N51143E004300",
                // A point with neither name nor identifier: a bare position.
                "N51099E004509",
                "LIERA,N51071E004359", "WILLE,N51041E004233",
                // The second visit to Buggenhoutbos, under the first's name: one name at one
                // place, which a GPS 175 builds once and visits again.
                "BUGGE,N51000E004129",
                "LONDI,N50594E004179",
                "EBGB",
            ),
            route.identifiers,
        )
        assertEquals("EBGB", route.departure!!.airport)
        assertEquals("EBGB", route.arrival!!.airport)
        val nik = route.enroute[2] as Waypoint
        assertEquals("NIK", nik.ident, "a VOR keeps its identifier")
        assertEquals("N51099E004110", nik.at!!.ident)
        assertTrue(route.enroute[0] is UserWaypoint)
        assertTrue(route.enroute[3] is UserWaypoint, "a <sym> with no name is no database point")
        assertTrue(route.enroute[7] is Coordinate)

        // What each model is sent. A GTN names an imported user waypoint itself, so the pilot's
        // own points go to it as positions, and the points SkyDemon stated from its database keep
        // their names. KALLO and the other reporting points are stated by name alone, with no
        // <sym>, so they are user waypoints as far as the file says, and so is D: sent to a GTN
        // by name, it was locked as a point the database cannot place.
        assertEquals(
            ROUTE_PREFIX + ":F:EBGB,N50569E004235:F:KAPEL,N51011E004222:F:BUGGE,N51000E004129" +
                ":F:NIK,N51099E004110:F:D,N51172E004140:F:KALLO,N51152E004169" +
                ":F:PORTA,N51138E004265:F:ALBER,N51143E004300:F:WPT1,N51099E004509" +
                ":F:LIERA,N51071E004359:F:WILLE,N51041E004233:F:BUGGE,N51000E004129" +
                ":F:LONDI,N50594E004179:F:EBGB,N50569E004235",
            route.render(Profiles.GPS175),
        )
        assertEquals(
            ROUTE_PREFIX + ":F:EBGB,N50569E004235:F:N51011E004222:F:N51000E004129" +
                ":F:NIK,N51099E004110:F:N51172E004140:F:N51152E004169" +
                ":F:N51138E004265:F:N51143E004300:F:N51099E004509" +
                ":F:N51071E004359:F:N51041E004233:F:N51000E004129" +
                ":F:N50594E004179:F:EBGB,N50569E004235",
            route.render(Profiles.GTN),
        )
    }

    @Test
    fun `a route between two unlicensed strips has no ICAO at either end`() {
        // Little Snoring and Badminton are private strips with no identifier at all, so neither
        // end of the route can be an aerodrome.
        val route = RouteImporter.import("x.GPX", fixture("skydemon-strips.GPX"))
        assertNull(route.departure)
        assertNull(route.arrival)
        assertEquals(
            listOf(
                "LITTL,N52516E000545", "KINGS,N52451E000237",
                // Two aerodromes overflown en route, which do have identifiers and travel as them,
                // each with the position the file gives it, which the box keeps aside.
                "EGSF", "EGBW",
                "STROU,N51450W002120", "BADMI,N51329W002182",
            ),
            route.identifiers,
        )
        assertEquals(
            ROUTE_PREFIX + ":F:LITTL,N52516E000545:F:KINGS,N52451E000237" +
                ":F:EGSF,N52281W000150:F:EGBW,N52115W001369" +
                ":F:STROU,N51450W002120:F:BADMI,N51329W002182",
            route.render(Profiles.GPS175),
        )
    }

    @Test
    fun `a waypoint library is refused as a library`() {
        // SkyDemon's Tools menu exports one of these, and it is a set of places with no order to
        // fly them in. The GPX reader's fallback from <rte> to <wpt> would otherwise import a
        // library of castles as a navigation, in alphabetical order.
        val e = runCatching {
            RouteImporter.import("Castles.userwaypoints.gpx", fixture("skydemon.userwaypoints.gpx"))
        }.exceptionOrNull()
        assertTrue(e is RouteParseException)
        assertTrue(e.message!!.contains("waypoint library"), "$e")
    }

    @Test
    fun `an upper case extension is still a GPX`() {
        // Every SkyDemon route exported from the Windows planner in the sample set is named .GPX.
        assertEquals(
            RouteImporter.import("route.gpx", fixture("skydemon-strips.GPX")).identifiers,
            RouteImporter.import("route.GPX", fixture("skydemon-strips.GPX")).identifiers,
        )
    }

    @Test
    fun `the native format is recognised with no file name at all`() {
        // A share can lose the name, so the root element has to be enough.
        val route = RouteImporter.import(null, fixture("skydemon.flightplan"))
        assertEquals(nativePositions, route.identifiers)
        assertTrue(route.fromSkyDemonFlightplan)
    }

    /** A point as SkyDemon writes it: its name, its identifier if it has one, its position. */
    private class Point(val name: String, val sym: String?, val lat: String, val lon: String)

    private val lognes = Point("Lognes Emerainville", "LFPL", "48.821945", "2.622778")
    private val melun = Point("Melun", "MLN", "48.455776", "2.813292")
    private val farm = Point("Ferme", null, "48.763828", "2.671739")
    private val coulommiers = Point("Coulommiers Voisins", "LFPK", "48.837502", "3.014444")
    private val villaroche = Point("Melun Villaroche", "LFPM", "48.605278", "2.670778")

    /** A route GPX as SkyDemon writes one, named after its two ends, or as another app might. */
    private fun gpx(name: String, vararg points: Point, skyDemon: Boolean = true): ByteArray {
        val by = if (skyDemon) {
            """xmlns:skd="http://www.skydemon.aero/gpxextensions" creator="SkyDemon""""
        } else {
            """creator="Other""""
        }
        val rtepts = points.joinToString("") { p ->
            val sym = p.sym?.let { "<sym>$it</sym>" }.orEmpty()
            """<rtept lat="${p.lat}" lon="${p.lon}"><name>${p.name}</name>$sym</rtept>"""
        }
        val doc = """<gpx $by xmlns="http://www.topografix.com/GPX/1/1">""" +
            "<rte><name>$name</name>$rtepts</rte></gpx>"
        return doc.encodeToByteArray()
    }

    private val toCoulommiers = "Lognes Emerainville - Coulommiers Voisins"

    /** `WP - ` marks the pilot's own point, which stays one at an end, whatever its name. */
    @Test
    fun `a waypoint of the pilot's at an end stays a point`() {
        val home = Point("WP - HOME", null, "48.75", "2.7")
        val plan = gpx("Lognes Emerainville - WP - HOME", lognes, home)
        val route = RouteImporter.import("x.gpx", plan)
        assertEquals(listOf("LFPL", "HOME,N48450E002420"), route.identifiers)
        assertNull(route.arrival)
    }

    @Test
    fun `the alternate a GPX ends with is set aside`() {
        val plan = gpx(toCoulommiers, lognes, coulommiers, villaroche)
        assertEquals(listOf("LFPL", "LFPK"), RouteImporter.import("x.gpx", plan).identifiers)

        val circuit = "Lognes Emerainville - Lognes Emerainville"
        val round = RouteImporter.import("x.gpx", gpx(circuit, lognes, melun, lognes, villaroche))
        assertEquals(listOf("LFPL", "MLN", "LFPL"), round.identifiers)
    }

    /**
     * SkyDemon takes any aerodrome for an alternate. One with no ICAO code is a user waypoint
     * named after it in the `.fpl`, and in the GPX has its name and no `<sym>`, or a local one.
     */
    @Test
    fun `an alternate with no ICAO code is set aside`() {
        val strip = Point("Ferme", "FERME1", farm.lat, farm.lon)
        val plan = fpl(
            "LFPL LFPK", lognes to "AIRPORT", coulommiers to "AIRPORT", strip to "USER WAYPOINT",
        )
        val route = RouteImporter.import("x.fpl", plan)
        assertEquals(listOf("LFPL", "LFPK"), route.identifiers)
        assertEquals("LFPK", route.arrival?.airport)

        val local = Point("Ferme", "LF7752", farm.lat, farm.lon)
        for (alternate in listOf(farm, local)) {
            val gpx = gpx(toCoulommiers, lognes, coulommiers, alternate)
            assertEquals(listOf("LFPL", "LFPK"), RouteImporter.import("x.gpx", gpx).identifiers)
        }
    }

    /**
     * An aerodrome with no ICAO code has its local identifier in `<sym>`, longer than any a
     * navigator holds, so the point goes by its name and position, en route or at an end.
     */
    @Test
    fun `a local identifier gives way to the point's name`() {
        val local = Point("Ferme", "LF7752", farm.lat, farm.lon)
        val through = RouteImporter.import("x.gpx", gpx(toCoulommiers, lognes, local, coulommiers))
        assertEquals(listOf("LFPL", "FERME,N48458E002403", "LFPK"), through.identifiers)

        val ending = gpx("Lognes Emerainville - Ferme", lognes, melun, local)
        val to = RouteImporter.import("x.gpx", ending)
        assertEquals(listOf("LFPL", "MLN", "FERME,N48458E002403"), to.identifiers)
        assertNull(to.arrival)
    }

    /**
     * A destination at a bare position has no name, and the route's name ends with its position,
     * in the format the pilot chose and the separators of the device's language. SkyDemon 4.3.4
     * wrote the first.
     */
    @Test
    fun `the alternate after a destination at a bare position is set aside`() {
        val bare = Point("", null, farm.lat, farm.lon)
        val ends = listOf(
            "N484550 E0024018", "N4845.83 E00240.30", "N4845,83 E00240,30", "48.764,2.672",
            "48,764;2,672",
        )
        for (end in ends) {
            val plan = gpx("Lognes Emerainville - $end", lognes, melun, bare, villaroche)
            val route = RouteImporter.import("x.gpx", plan)
            assertEquals(listOf("LFPL", "MLN", "N48458E002403"), route.identifiers, end)
        }

        val south = Point("", null, "-33.864722", "-70.500000")
        val chile = gpx("Lognes Emerainville - S335153 W0703000", lognes, melun, south, villaroche)
        assertEquals(3, RouteImporter.import("x.gpx", chile).identifiers.size)

        // A position elsewhere names no point here, and one at the last point names it.
        val far = gpx("Lognes Emerainville - N484400 E0024018", lognes, melun, bare, villaroche)
        assertEquals(4, RouteImporter.import("x.gpx", far).identifiers.size)
        val last = gpx("Lognes Emerainville - N483619 E0024015", lognes, bare, villaroche)
        assertEquals(3, RouteImporter.import("x.gpx", last).identifiers.size)
    }

    @Test
    fun `a GPX that ends at its destination keeps it`() {
        val route = RouteImporter.import("x.gpx", gpx(toCoulommiers, lognes, melun, coulommiers))
        assertEquals(listOf("LFPL", "MLN", "LFPK"), route.identifiers)

        // The alternate is an aerodrome, with a name, so a bare position after the destination
        // is no alternate.
        val bare = Point("", null, farm.lat, farm.lon)
        val farmed = gpx("Lognes Emerainville - Melun", lognes, melun, bare)
        assertEquals(3, RouteImporter.import("x.gpx", farmed).identifiers.size)

        // A destination named after the point before it, and something more, stays.
        val after = Point("Coulommiers", null, "48.8", "3.0")
        val suffixed = Point("Voisins - Coulommiers", "LFPK", "48.837502", "3.014444")
        val named = gpx("Lognes Emerainville - Voisins - Coulommiers", lognes, after, suffixed)
        assertEquals(3, RouteImporter.import("x.gpx", named).identifiers.size)

        // Another app's GPX says nothing of an alternate.
        val other = gpx(toCoulommiers, lognes, coulommiers, villaroche, skyDemon = false)
        assertEquals(3, RouteImporter.import("x.gpx", other).identifiers.size)
    }

    /** A Garmin flight plan as SkyDemon writes one, each point listed once in its table. */
    private fun fpl(routeName: String, vararg points: Pair<Point, String>): ByteArray {
        val table = points.joinToString("") { (p, type) ->
            "<waypoint><identifier>${p.sym ?: "MISC1"}</identifier><type>$type</type>" +
                "<country-code /><lat>${p.lat}</lat><lon>${p.lon}</lon></waypoint>"
        }
        val route = points.joinToString("") { (p, type) ->
            "<route-point><waypoint-identifier>${p.sym ?: "MISC1"}</waypoint-identifier>" +
                "<waypoint-type>$type</waypoint-type><waypoint-country-code /></route-point>"
        }
        val doc = "<flight-plan xmlns=\"http://www8.garmin.com/xmlschemas/FlightPlan/v1\">" +
            "<waypoint-table>$table</waypoint-table>" +
            "<route><route-name>$routeName</route-name>$route</route></flight-plan>"
        return doc.encodeToByteArray()
    }

    /** ZZZZ names the start first, as `<route-name>` names a route by its two ends. */
    @Test
    fun `a departure with no ICAO code stays the point it is`() {
        val plan = fpl("ZZZZ LFPL", farm to "USER WAYPOINT", melun to "VOR", lognes to "AIRPORT")
        val route = RouteImporter.import("x.fpl", plan)
        assertEquals(listOf("MISC1,N48458E002403", "MLN", "LFPL"), route.identifiers)
        assertNull(route.departure)
    }

    /** `MISC1` looks like SD-VFR's `LFPLL` for LFPL, but ZZZZ says it is no aerodrome. */
    @Test
    fun `a destination with no ICAO code stays the point it is`() {
        val plan = fpl("LFPL ZZZZ", lognes to "AIRPORT", melun to "VOR", farm to "USER WAYPOINT")
        val route = RouteImporter.import("x.fpl", plan)
        assertEquals(listOf("LFPL", "MLN", "MISC1,N48458E002403"), route.identifiers)
        assertNull(route.arrival)
    }

    /**
     * The pilot's own identifier in four capitals, or a database point of four letters, reads as
     * an ICAO code elsewhere. ZZZZ overrules both.
     */
    @Test
    fun `an end with no ICAO code stays a point whatever its name`() {
        val home = Point("Home", "HOME", farm.lat, farm.lon)
        val user = fpl("LFPL ZZZZ", lognes to "AIRPORT", melun to "VOR", home to "USER WAYPOINT")
        val route = RouteImporter.import("x.fpl", user)
        assertEquals(listOf("LFPL", "MLN", "HOME,N48458E002403"), route.identifiers)
        assertNull(route.arrival)

        val abby = Point("Abby", "ABBY", farm.lat, farm.lon)
        val database = fpl("LFPL ZZZZ", lognes to "AIRPORT", melun to "VOR", abby to "INT")
        assertNull(RouteImporter.import("x.fpl", database).arrival)
    }

    /**
     * A destination with no ICAO code that is its own alternate ends the route twice, and the two
     * fold into one point, which stays the point it is.
     */
    @Test
    fun `an end with no ICAO code listed twice stays a point`() {
        val strip = Point("Ferme", "FERME1", farm.lat, farm.lon)
        val plan = fpl(
            "LFPL ZZZZ",
            lognes to "AIRPORT", melun to "VOR", strip to "USER WAYPOINT", strip to "USER WAYPOINT",
        )
        val route = RouteImporter.import("x.fpl", plan)
        assertEquals(listOf("LFPL", "MLN", "FERME,N48458E002403"), route.identifiers)
        assertNull(route.arrival)
    }

    /** A route name of another shape than SkyDemon's two ends says nothing of them. */
    @Test
    fun `a route name of one word or of four names no end`() {
        val one = fpl("ZZZZ", lognes to "AIRPORT", melun to "VOR", coulommiers to "AIRPORT")
        assertEquals(listOf("LFPL", "MLN", "LFPK"), RouteImporter.import("x.fpl", one).identifiers)

        val four = fpl(
            "LFPL LFPK VIA MLN", lognes to "AIRPORT", melun to "VOR", coulommiers to "AIRPORT",
        )
        assertEquals(listOf("LFPL", "MLN", "LFPK"), RouteImporter.import("x.fpl", four).identifiers)
    }

    /** With no ICAO code at the destination, an aerodrome after it can only be the alternate. */
    @Test
    fun `the alternate after a destination with no ICAO code is set aside`() {
        val plan = fpl(
            "LFPL ZZZZ",
            lognes to "AIRPORT", melun to "VOR", farm to "USER WAYPOINT", villaroche to "AIRPORT",
        )
        val route = RouteImporter.import("x.fpl", plan)
        assertEquals(listOf("LFPL", "MLN", "MISC1,N48458E002403"), route.identifiers)

        // An aerodrome before the last says the file contradicts itself, which is left as it is.
        val odd = fpl(
            "LFPL ZZZZ", lognes to "AIRPORT", coulommiers to "AIRPORT", villaroche to "AIRPORT",
        )
        assertEquals(3, RouteImporter.import("x.fpl", odd).identifiers.size)

        // An aerodrome with no ICAO code may be the destination itself.
        val strip = Point("Ferme", "O69", "48.763828", "2.671739")
        val coded = fpl("LFPL ZZZZ", lognes to "AIRPORT", melun to "VOR", strip to "AIRPORT")
        assertEquals(3, RouteImporter.import("x.fpl", coded).identifiers.size)
    }
}
