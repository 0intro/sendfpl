package app.sendfpl.route

import app.sendfpl.cxp.Problem
import app.sendfpl.cxp.Profiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Routes as ForeFlight 18.9 shares them with SHARE FPL FILE: Garmin's flight plan, one list of
 * points written into both the table and the route, with no country code, an aerodrome typed
 * `AIRPORT`, a reporting point `INT` and the pilot's own waypoint `USER WAYPOINT`, in UTF-16
 * under a declaration of UTF-8.
 */
class ForeFlightTest {

    /** A point as ForeFlight lists it. */
    private data class Point(val name: String, val type: String, val lat: String, val lon: String)

    /** The file ForeFlight shares for [points], named after its two ends. */
    private fun foreFlight(vararg points: Point): ByteArray {
        fun each(f: (Point) -> String) = points.joinToString("") { f(it) }
        val text = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<flight-plan xmlns=\"http://www8.garmin.com/xmlschemas/FlightPlan/v1\">\n" +
            "<created></created>\n" +
            "<aircraft>\n    <aircraft-tailnumber></aircraft-tailnumber>\n</aircraft>\n" +
            "<flight-data>\n    <etd-zulu></etd-zulu>\n    <altitude-ft>-1</altitude-ft>\n" +
            "</flight-data>\n<waypoint-table>\n" +
            each {
                "    <waypoint>\n        <identifier>${it.name}</identifier>\n" +
                    "        <type>${it.type}</type>\n        <lat>${it.lat}</lat>\n" +
                    "        <lon>${it.lon}</lon>\n        <altitude-ft></altitude-ft>\n" +
                    "    </waypoint>\n"
            } +
            "</waypoint-table>\n<route>\n" +
            "    <route-name>${points.first().name} TO ${points.last().name}</route-name>\n" +
            "    <flight-plan-index>1</flight-plan-index>\n" +
            each {
                "    <route-point>\n" +
                    "        <waypoint-identifier>${it.name}</waypoint-identifier>\n" +
                    "        <waypoint-type>${it.type}</waypoint-type>\n    </route-point>\n"
            } +
            "</route>\n</flight-plan>\n"
        return utf16le("\uFEFF" + text)
    }

    private fun utf16le(s: String): ByteArray = ByteArray(s.length * 2).also { out ->
        s.forEachIndexed { i, c ->
            out[2 * i] = c.code.toByte()
            out[2 * i + 1] = (c.code shr 8).toByte()
        }
    }

    private val lognes = Point("LFPL", "AIRPORT", "48.821944", "2.622778")
    private val melun = Point("LFPM", "AIRPORT", "48.605278", "2.670833")
    private val troyes = Point("LFQB", "AIRPORT", "48.321667", "4.016667")

    @Test
    fun `aerodromes go by their ICAO codes with ForeFlight's positions`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("LFPK", "AIRPORT", "48.8375", "3.014444"),
                Point("LFFZ", "AIRPORT", "48.709444", "3.762778"),
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "LFPK", "LFFZ", "LFQB"), route.identifiers)
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:LFPK,N48502E003009:F:LFFZ,N48426E003458:" +
                "F:LFQB,N48193E004010",
            route.render(Profiles.GPS175),
        )
    }

    /** Renamed, or shared with no name, ForeFlight's file is known by its content. */
    @Test
    fun `a ForeFlight file is read whatever its name`() {
        val bytes = foreFlight(lognes, melun, troyes)
        for (name in listOf("ForeFlight", "ForeFlight.xml", null)) {
            val route = RouteImporter.import(name, bytes)
            assertEquals(listOf("LFPL", "LFPM", "LFQB"), route.identifiers, name)
        }
    }

    /**
     * A VOR and an NDB go by their identifiers to every model. A fix ForeFlight types `INT` goes as
     * the file's own point: by name and position to a GPS 175, and as its position to a GTN.
     */
    @Test
    fun `navaids go by their identifiers and fixes as the file's own`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("BT", "VOR", "48.974667", "2.455167"),
                Point("TA", "NDB", "48.771583", "2.097444"),
                Point("LUREN", "INT", "48.025833", "3.913889"),
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "BT", "TA", "LUREN,N48015E003548", "LFQB"), route.identifiers)
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:BT,N48585E002273:F:TA,N48463E002058:" +
                "F:LUREN,N48015E003548:F:LFQB,N48193E004010",
            route.render(Profiles.GPS175),
        )
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:BT,N48585E002273:F:TA,N48463E002058:" +
                "F:N48015E003548:F:LFQB,N48193E004010",
            route.render(Profiles.GTN),
        )
    }

    /**
     * A departure and an arrival come as their fixes, with no procedure named, `DER12` the end of
     * runway 12, a name of ForeFlight's own. The Agen VOR inside the arrival comes typed empty.
     * Each goes as the file's own point: a GPS 175 keeps every name in the plan, and the GTNs and
     * the G1000 NXi are sent the positions.
     */
    @Test
    fun `procedures come as their fixes`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("LFOB", "AIRPORT", "49.454444", "2.112778"),
                Point("DER12", "INT", "49.446206", "2.131733"),
                Point("ATREX", "INT", "49.785278", "2.368611"),
                Point("AGN", "", "43.888028", "0.872861"),
                Point("D215T", "INT", "43.619336", "0.605572"),
                Point("TEPTI", "INT", "43.409333", "0.39875"),
                Point("LFBP", "AIRPORT", "43.38", "-0.418611"),
            ),
        )
        assertEquals(
            listOf(
                "LFOB", "DER12,N49268E002079", "ATREX,N49471E002221", "AGN,N43533E000524",
                "D215T,N43372E000363", "TEPTI,N43246E000239", "LFBP",
            ),
            route.identifiers,
        )
        assertEquals(
            "FPN/RI:F:LFOB,N49273E002068:F:DER12,N49268E002079:F:ATREX,N49471E002221:" +
                "F:AGN,N43533E000524:F:D215T,N43372E000363:F:TEPTI,N43246E000239:" +
                "F:LFBP,N43228W000251",
            route.render(Profiles.GPS175),
        )
        for (device in listOf(Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            assertEquals(
                "FPN/RI:F:LFOB,N49273E002068:F:N49268E002079:F:N49471E002221:" +
                    "F:N43533E000524:F:N43372E000363:F:N43246E000239:F:LFBP,N43228W000251",
                route.render(device),
                device.name,
            )
        }
    }

    /**
     * A hold comes as the racetrack ForeFlight draws for it, `Hold-Loc-0` and up typed empty
     * between two copies of the fix. The route leaves the racetrack out, keeps the fix once and
     * names it, for the pilot to fly the hold from the navigator.
     */
    @Test
    fun `a hold's racetrack is left out and its fix named`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                clm,
                Point("Hold-Loc-0", "", "48.84407582911325", "3.021671870682781"),
                Point("Hold-Loc-1", "", "48.84158785645909", "3.02856056317296"),
                Point("Hold-Loc-2", "", "48.83755407215791", "3.03347739903063"),
                clm,
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "CLM", "LFQB"), route.identifiers)
        assertEquals(listOf("CLM"), route.holdsLeftOut)
        for (device in listOf(Profiles.GPS175, Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            assertEquals(
                "FPN/RI:F:LFPL,N48493E002374:F:CLM,N48507E003008:F:LFQB,N48193E004010",
                route.render(device),
                device.name,
            )
        }
    }

    /**
     * An approach comes as its points typed empty, and its hold in lieu of a procedure turn as a
     * racetrack, `H-01` and up. The racetrack is left out as a hold's, and the approach's own
     * points stay at ForeFlight's positions.
     */
    @Test
    fun `an approach keeps its points and leaves out its hold's racetrack`() {
        val nexot = Point("NEXOT", "", "48.49525", "3.987972")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                nexot,
                Point("H-01", "", "48.4930516718725", "3.988014992556828"),
                Point("H-02", "", "48.49076988873236", "3.987468762780509"),
                Point("H-03", "", "48.48858562346509", "3.986333042255069"),
                nexot,
                Point("FQB17", "", "48.422417", "4.000028"),
                Point("RW17", "", "48.329492", "4.015328"),
                troyes,
            ),
        )
        assertEquals(
            listOf(
                "LFPL", "NEXOT,N48297E003593", "FQB17,N48253E004000", "RW17,N48198E004009",
                "LFQB",
            ),
            route.identifiers,
        )
        assertEquals(listOf("NEXOT"), route.holdsLeftOut)
    }

    /** Two holds are each left out, their fixes named in route order. */
    @Test
    fun `two holds are each left out and named`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val mln = Point("MLN", "VOR", "48.4555", "2.8137")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                clm,
                Point("Hold-Loc-0", "", "48.84407582911325", "3.021671870682781"),
                Point("Hold-Loc-1", "", "48.84158785645909", "3.02856056317296"),
                clm,
                mln,
                Point("Hold-Loc-0", "", "48.4549", "2.8215"),
                Point("Hold-Loc-1", "", "48.4523", "2.8284"),
                mln,
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "CLM", "MLN", "LFQB"), route.identifiers)
        assertEquals(listOf("CLM", "MLN"), route.holdsLeftOut)
    }

    /** A hold at the destination is left out, and the route still ends there. */
    @Test
    fun `a hold at the destination is left out and named`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                troyes,
                Point("Hold-Loc-0", "", "48.3211", "4.0245"),
                Point("Hold-Loc-1", "", "48.3186", "4.0314"),
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "LFQB"), route.identifiers)
        assertEquals(listOf("LFQB"), route.holdsLeftOut)
    }

    /** The note names a hold's fix as the route box shows it, the pilot's waypoint cut to five. */
    @Test
    fun `a hold's fix is named as the route box shows it`() {
        val farm = Point("MAFERME7", "USER WAYPOINT", "48.7", "3.3")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                farm,
                Point("Hold-Loc-0", "", "48.6994", "3.3078"),
                Point("Hold-Loc-1", "", "48.6969", "3.3147"),
                farm,
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "MAFER,N48420E003180", "LFQB"), route.identifiers)
        assertEquals(listOf("MAFER"), route.holdsLeftOut)
    }

    /**
     * A point named like a racetrack's is left out only between two copies of one fix, where
     * ForeFlight draws a hold: alone, or the pilot's own waypoint, it stays a point.
     */
    @Test
    fun `a point named like a racetrack's stays unless it brackets a fix`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val lone = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(lognes, clm, Point("H-1", "", "48.75", "3.5"), troyes),
        )
        assertEquals(listOf("LFPL", "CLM", "H1,N48450E003300", "LFQB"), lone.identifiers)
        assertEquals(emptyList(), lone.holdsLeftOut)
        val own = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(lognes, clm, Point("H-1", "USER WAYPOINT", "48.75", "3.5"), clm, troyes),
        )
        assertEquals(listOf("LFPL", "CLM", "H1,N48450E003300", "CLM", "LFQB"), own.identifiers)
        assertEquals(emptyList(), own.holdsLeftOut)
    }

    /** A hold at the departure is left out, and the route still starts there. */
    @Test
    fun `a hold at the departure is left out and named`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("Hold-Loc-0", "", "48.8213", "2.6306"),
                Point("Hold-Loc-1", "", "48.8188", "2.6375"),
                lognes,
                clm,
                troyes,
            ),
        )
        assertEquals(listOf("LFPL", "CLM", "LFQB"), route.identifiers)
        assertEquals(listOf("LFPL"), route.holdsLeftOut)
    }

    /**
     * A fix held at two visits, or held twice in a row, is named once: the note names the fixes to
     * set a hold up at.
     */
    @Test
    fun `a fix held twice is named once`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val mln = Point("MLN", "VOR", "48.4555", "2.8137")
        val race = listOf(
            Point("Hold-Loc-0", "", "48.84407582911325", "3.021671870682781"),
            Point("Hold-Loc-1", "", "48.84158785645909", "3.02856056317296"),
        )
        val visits = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes, clm, *race.toTypedArray(), clm, mln, clm, *race.toTypedArray(), clm, troyes,
            ),
        )
        assertEquals(listOf("LFPL", "CLM", "MLN", "CLM", "LFQB"), visits.identifiers)
        assertEquals(listOf("CLM"), visits.holdsLeftOut)
        val twice = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(lognes, clm, *race.toTypedArray(), clm, *race.toTypedArray(), clm, troyes),
        )
        assertEquals(listOf("LFPL", "CLM", "LFQB"), twice.identifiers)
        assertEquals(listOf("CLM"), twice.holdsLeftOut)
    }

    /**
     * ForeFlight writes an arrival into an approach whole: the arrival through NEXOT, typed `INT`,
     * to ABSEG, then the approach from NEXOT again, typed empty, its hold in lieu between two such
     * copies. The racetrack goes, and NEXOT stays twice under one name.
     */
    @Test
    fun `an arrival into an approach keeps both and leaves out the hold`() {
        val nexot = Point("NEXOT", "", "48.49525", "3.987972")
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("CTL", "", "49.13775", "3.577694"),
                Point("ARSIL", "INT", "48.56", "4.061667"),
                Point("NEXOT", "INT", "48.49525", "3.987972"),
                Point("ABSEG", "INT", "48.26075", "3.876083"),
                nexot,
                Point("H-01", "", "48.4930516718725", "3.988014992556828"),
                Point("H-02", "", "48.49076988873236", "3.987468762780509"),
                Point("H-03", "", "48.48858562346509", "3.986333042255069"),
                nexot,
                Point("FQB17", "", "48.422417", "4.000028"),
                Point("RW17", "", "48.329492", "4.015328"),
                troyes,
            ),
        )
        assertEquals(
            listOf(
                "LFPL", "CTL,N49083E003347", "ARSIL,N48336E004037", "NEXOT,N48297E003593",
                "ABSEG,N48156E003526", "NEXOT,N48297E003593", "FQB17,N48253E004000",
                "RW17,N48198E004009", "LFQB",
            ),
            route.identifiers,
        )
        assertEquals(listOf("NEXOT"), route.holdsLeftOut)
    }

    /**
     * Copies of a hold's fix typed otherwise, `INT` and empty, still bracket its racetrack: they
     * are one place, which is what [RouteImporter] compares.
     */
    @Test
    fun `copies of a fix typed otherwise still bracket its hold`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("ARSIL", "INT", "48.56", "4.061667"),
                Point("NEXOT", "INT", "48.49525", "3.987972"),
                Point("H-01", "", "48.4930516718725", "3.988014992556828"),
                Point("H-02", "", "48.49076988873236", "3.987468762780509"),
                Point("NEXOT", "", "48.49525", "3.987972"),
                Point("FQB17", "", "48.422417", "4.000028"),
                Point("RW17", "", "48.329492", "4.015328"),
                troyes,
            ),
        )
        assertEquals(
            listOf(
                "LFPL", "ARSIL,N48336E004037", "NEXOT,N48297E003593", "FQB17,N48253E004000",
                "RW17,N48198E004009", "LFQB",
            ),
            route.identifiers,
        )
        assertEquals(listOf("NEXOT"), route.holdsLeftOut)
    }

    /** A file that is a hold alone leaves one place, and nothing to fly. */
    @Test
    fun `a file that is a hold alone is refused as one place`() {
        val clm = Point("CLM", "VOR", "48.844639", "3.013861")
        val thrown = assertFailsWith<RouteParseException> {
            RouteImporter.import(
                "ForeFlight.fpl",
                foreFlight(
                    clm,
                    Point("Hold-Loc-0", "", "48.84407582911325", "3.021671870682781"),
                    Point("Hold-Loc-1", "", "48.84158785645909", "3.02856056317296"),
                    clm,
                ),
            )
        }
        assertEquals(Problem.AllPointsSame, thrown.problem)
    }

    /**
     * Two places a file calls D take names of their own, around the D1 a third point holds: a
     * colliding group's index names go around a name only one place wants.
     */
    @Test
    fun `a name one place holds is kept from a colliding group`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("D", "INT", "48.6", "3.2"),
                Point("D1", "INT", "48.65", "3.3"),
                Point("D", "INT", "48.7", "3.5"),
                troyes,
            ),
        )
        assertEquals(
            listOf("LFPL", "D01,N48360E003120", "D1,N48390E003180", "D3,N48420E003300", "LFQB"),
            route.identifiers,
        )
    }

    /** A round trip lists its aerodrome twice, in the table as in the route. */
    @Test
    fun `a round trip starts and ends at its aerodrome`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(lognes, Point("CLM", "VOR", "48.844639", "3.013861"), lognes),
        )
        assertEquals(listOf("LFPL", "CLM", "LFPL"), route.identifiers)
        assertEquals("LFPL", route.departure?.airport)
        assertEquals("LFPL", route.arrival?.airport)
    }

    /**
     * A reporting point goes by the name ForeFlight gives it to a GPS 175, which for these three is
     * the GPS 175's own too, and as its position to a GTN, at ForeFlight's position. ForeFlight's
     * `PLMON` lies at 57.5 N 7.7 W, and the route goes there, as ForeFlight drew it.
     */
    @Test
    fun `reporting points go by their names and positions`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("PLE", "INT", "48.83", "2.706111"),
                Point("PLMON", "INT", "57.526389", "-7.694167"),
                Point("PBE1", "INT", "48.898611", "2.557222"),
                Point("PMN", "INT", "48.694167", "2.720556"),
                melun,
            ),
        )
        assertEquals(
            listOf(
                "LFPL", "PLE,N48498E002424", "PLMON,N57316W007417", "PBE1,N48539E002334",
                "PMN,N48417E002432", "LFPM",
            ),
            route.identifiers,
        )
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:PLE,N48498E002424:F:PLMON,N57316W007417:" +
                "F:PBE1,N48539E002334:F:PMN,N48417E002432:F:LFPM,N48363E002402",
            route.render(Profiles.GPS175),
        )
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:N48498E002424:F:N57316W007417:" +
                "F:N48539E002334:F:N48417E002432:F:LFPM,N48363E002402",
            route.render(Profiles.GTN),
        )
    }

    /**
     * ForeFlight types `INT` a reporting point it names itself, `MTEMO` for Mont d'Est, which a GPS
     * 175's card calls `PLMON`, as it types a database's fix, and a GTN locks a name its database
     * lacks. So every `INT` point of its file goes as the file's own: by name and position to a GPS
     * 175, which keeps it in the plan, and as its position to the GTNs and the G1000 NXi.
     */
    @Test
    fun `a reporting point ForeFlight names itself reaches a GTN as its position`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(lognes, melun, Point("MTEMO", "INT", "48.836111", "2.555556")),
        )
        assertEquals(listOf("LFPL", "LFPM", "MTEMO,N48502E002333"), route.identifiers)
        assertNull(route.arrival)
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:LFPM,N48363E002402:F:MTEMO,N48502E002333",
            route.render(Profiles.GPS175),
        )
        for (device in listOf(Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            assertEquals(
                "FPN/RI:F:LFPL,N48493E002374:F:LFPM,N48363E002402:F:N48502E002333",
                route.render(device),
                device.name,
            )
        }
    }

    /** The pilot's own waypoints go by name and position. */
    @Test
    fun `user waypoints go by name and position`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("ABC", "USER WAYPOINT", "44.00662606531673", "4.745948807467008"),
                Point("DEF", "USER WAYPOINT", "48.14501592583088", "3.826548177371955"),
            ),
        )
        assertEquals(listOf("ABC,N44004E004448", "DEF,N48087E003496"), route.identifiers)
    }

    /**
     * A user waypoint at an end stays the pilot's point, whatever its name: a file that types its
     * aerodromes `AIRPORT` names an aerodrome that way. `HOME` reads like an ICAO code, and
     * `FERME1` like SD-VFR's decorated form of an aerodrome `FERM`.
     */
    @Test
    fun `a user waypoint at an end stays a user waypoint`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("HOME", "USER WAYPOINT", "48.75", "2.7"),
                lognes,
                Point("FERME1", "USER WAYPOINT", "48.6", "3.5"),
            ),
        )
        assertEquals(listOf("HOME,N48450E002420", "LFPL", "FERME,N48360E003300"), route.identifiers)
        assertNull(route.departure)
        assertNull(route.arrival)
    }

    /**
     * A route of the pilot's own waypoints alone, between two private strips, types no point
     * `AIRPORT`, and its file is still ForeFlight's, which its `<flight-data>` shows: `HOME` and
     * `FERME1` stay points, where SD-VFR's decorated form would make them aerodromes.
     */
    @Test
    fun `a route of user waypoints alone keeps them points`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("HOME", "USER WAYPOINT", "48.75", "2.7"),
                Point("FERME1", "USER WAYPOINT", "48.6", "3.5"),
            ),
        )
        assertEquals(listOf("HOME,N48450E002420", "FERME,N48360E003300"), route.identifiers)
        assertNull(route.departure)
        assertNull(route.arrival)
    }

    /**
     * A position the pilot typed, or one ForeFlight computed, has an empty type and a name in
     * ForeFlight's notation for it, with the phone's decimal separator. The name is the position
     * written out, so the point goes as its position. `4803E`, ARINC 424's name for a position,
     * is a name navigation databases use, and keeps it.
     */
    @Test
    fun `a typed or computed position goes as its position`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                lognes,
                Point("48,8N/2,9E", "", "48.8", "2.9"),
                Point("CLM/270/10", "", "48.84726887841403", "2.760803297971847"),
                Point("CLM270/BT135", "", "48.84832602462913", "2.640353304191084"),
                Point("4803E", "", "48", "3"),
                troyes,
            ),
        )
        assertEquals(
            listOf(
                "LFPL", "N48480E002540", "N48508E002456", "N48509E002384",
                "4803E,N48000E003000", "LFQB",
            ),
            route.identifiers,
        )
        assertEquals(
            "FPN/RI:F:LFPL,N48493E002374:F:N48480E002540:F:N48508E002456:F:N48509E002384:" +
                "F:N48000E003000:F:LFQB,N48193E004010",
            route.render(Profiles.GTN),
        )
    }

    /** ForeFlight's Identifier for a reporting point can be longer than a navigator reads. */
    @Test
    fun `a long ForeFlight Identifier goes as a named position`() {
        val route = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("EDDK", "AIRPORT", "50.865917", "7.142744"),
                Point("DKNOV2", "INT", "50.89833", "7.15332"),
                Point("EDKB", "AIRPORT", "50.774167", "7.163333"),
            ),
        )
        assertEquals(listOf("EDDK", "DKNO2,N50539E007092", "EDKB"), route.identifiers)
    }

    /**
     * A point the route passes twice keeps one name, which a GPS 175 builds once and visits again:
     * November 2 stays DKNO2 around November 1, and the pilot's strip stays HOME at both ends.
     */
    @Test
    fun `a point passed twice keeps its name`() {
        val nov2 = Point("DKNOV2", "INT", "50.89833", "7.15332")
        val reporting = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(
                Point("EDDK", "AIRPORT", "50.865917", "7.142744"),
                nov2,
                Point("DKNOV1", "INT", "50.95332", "7.18166"),
                nov2,
                Point("EDKB", "AIRPORT", "50.774167", "7.163333"),
            ),
        )
        assertEquals(
            listOf(
                "EDDK",
                "DKNO2,N50539E007092",
                "DKNO1,N50572E007109",
                "DKNO2,N50539E007092",
                "EDKB",
            ),
            reporting.identifiers,
        )

        val home = Point("HOME", "USER WAYPOINT", "48.75", "2.7")
        val round = RouteImporter.import(
            "ForeFlight.fpl",
            foreFlight(home, Point("CLM", "VOR", "48.845", "3.0145"), home),
        )
        assertEquals(listOf("HOME,N48450E002420", "CLM", "HOME,N48450E002420"), round.identifiers)
        assertEquals(
            "FPN/RI:F:HOME,N48450E002420:F:CLM,N48507E003009:F:HOME,N48450E002420",
            round.render(Profiles.GPS175),
        )
    }
}
