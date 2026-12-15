package app.sendfpl.route

import app.sendfpl.cxp.Problem
import app.sendfpl.cxp.Profiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What an import refuses rather than reads short, a stated name it sends by its position, and how
 * a typed route is split.
 */
class ImportRefusalTest {

    private fun gpx(vararg points: Pair<String, String>) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><rte>
        ${points.joinToString("") { (name, at) -> "<rtept $at><name>$name</name></rtept>" }}
        </rte></gpx>
    """.trimIndent().encodeToByteArray()

    private fun problem(file: String, bytes: ByteArray): Problem? =
        (runCatching { RouteImporter.import(file, bytes) }.exceptionOrNull() as? RouteParseException)?.problem

    /** A decimal comma is a position written wrong, not a position left out. */
    @Test
    fun `a position that does not read is refused rather than dropped`() {
        val bytes = gpx(
            "LOGNES" to """lat="48.82" lon="2.62"""",
            "CHATEAU" to """lat="48,5" lon="2.5"""",
            "MELUN" to """lat="48.6" lon="2.67"""",
        )
        assertEquals(Problem.UnreadablePosition("48,5"), problem("r.gpx", bytes))
    }

    @Test
    fun `a letter with no decomposition is spelled out rather than dropped`() {
        val route = RouteImporter.import(
            "r.gpx",
            gpx("Großenhain" to """lat="51.3" lon="13.55"""", "Kırklareli" to """lat="41.7" lon="27.2""""),
        )
        assertEquals(listOf("GROSS", "KIRKL"), route.identifiers.map { it.take(5) })
    }

    /** A KML placemark with [coordinates] in the middle of a route. */
    private fun kml(coordinates: String) = """
        <kml xmlns="http://www.opengis.net/kml/2.2"><Document>
        <Placemark><name>KSFO</name><Point><coordinates>-122.4,37.6,0</coordinates></Point></Placemark>
        <Placemark><name>Lobel</name><Point><coordinates>$coordinates</coordinates></Point></Placemark>
        <Placemark><name>KLAS</name><Point><coordinates>-115.2,36.1,0</coordinates></Point></Placemark>
        </Document></kml>
    """.trimIndent().encodeToByteArray()

    /**
     * A point is one tuple of two or three numbers. Read short, a decimal comma lands in range
     * somewhere else, and a point that gives none would go out as a bare name.
     */
    @Test
    fun `a KML point that is not one position is refused`() {
        for (written in listOf("2,87,48,79,0,0", "2.87,48.79,0 2.88,48.8,0", "2.87", "2.87,,48.79", "east,48.79")) {
            assertEquals(Problem.UnreadablePosition(written), problem("r.kml", kml(written)), written)
        }
        // Nothing written is no position.
        assertEquals(
            listOf("KSFO", "LOBEL", "KLAS"),
            RouteImporter.import("r.kml", kml(" ")).identifiers,
        )
    }

    /** A `.pln` with [position] as the middle point's `<WorldPosition>`. */
    private fun pln(position: String) = """
        <SimBase.Document><FlightPlan.FlightPlan>
          <ATCWaypoint id="KSFO"><ATCWaypointType>Airport</ATCWaypointType>
            <WorldPosition>N37° 37' 8.40",W122° 22' 30.00",+000000.00</WorldPosition>
            <ICAO><ICAOIdent>KSFO</ICAOIdent></ICAO></ATCWaypoint>
          <ATCWaypoint id="LOBELISQUE"><ATCWaypointType>User</ATCWaypointType>
            <WorldPosition>$position</WorldPosition></ATCWaypoint>
          <ATCWaypoint id="KLAS"><ATCWaypointType>Airport</ATCWaypointType>
            <WorldPosition>N36° 4' 48.00",W115° 9' 12.00",+000000.00</WorldPosition>
            <ICAO><ICAOIdent>KLAS</ICAOIdent></ICAO></ATCWaypoint>
        </FlightPlan.FlightPlan></SimBase.Document>
    """.trimIndent().encodeToByteArray()

    @Test
    fun `a pln position needs both halves in degrees and minutes and seconds`() {
        for (written in listOf(
            "N48° 47' 29,76\",E002° 52' 9,02\",+002000,00",
            "N48° 47' 29.76\",E2.8692,+002000.00",
            "N48° 47' 29.76\",N48° 47' 29.76\",+002000.00",
            "+002000.00",
        )) {
            assertEquals(Problem.UnreadablePosition(written), problem("r.pln", pln(written)), written)
        }
        assertEquals(
            "FPN/RI:F:KSFO,N37371W122225:F:LOBEL,N48475E002522:F:KLAS,N36048W115092",
            RouteImporter.import("r.pln", pln("N48° 47' 29.76\",E002° 52' 9.02\",+002000.00"))
                .render(Profiles.GPS175),
        )
    }

    @Test
    fun `a SkyDemon route that does not read says so in the pilot's language`() {
        val flightplan = """
            <DivelementsFlightPlanner>
              <PrimaryRoute CourseType="GreatCircle" Start="N495619.90 E0090345.20">
                <RhumbLineRoute To="N495837,00 E0090308.00" Level="MSL" />
              </PrimaryRoute>
            </DivelementsFlightPlanner>
        """.trimIndent()
        assertEquals(
            Problem.UnreadablePosition("N495837,00 E0090308.00"),
            problem("r.flightplan", flightplan.encodeToByteArray()),
        )
        assertEquals(
            Problem.TooFewPoints,
            problem("r.flightplan", "<DivelementsFlightPlanner><Aircraft /></DivelementsFlightPlanner>".encodeToByteArray()),
        )
    }

    /** None of the formats has one, and a document type is how an entity bomb gets in. */
    @Test
    fun `a document that declares a type is refused`() {
        val bytes = """
            <?xml version="1.0"?>
            <!DOCTYPE gpx [<!ENTITY a "aaaaaaaaaa">]>
            <gpx><rte><rtept lat="1" lon="1"><name>&a;</name></rtept></rte></gpx>
        """.trimIndent().encodeToByteArray()
        assertEquals(Problem.UnrecognisedFile, problem("r.gpx", bytes))
    }

    /**
     * A Garmin flight plan of [points], each listed once in its table: an identifier, a type, and
     * a position as `lat lon`, or none.
     */
    private fun fpl(vararg points: Triple<String, String, String?>): ByteArray {
        val table = points.joinToString("") { (ident, type, at) ->
            val position = at?.split(' ')?.let { (lat, lon) -> "<lat>$lat</lat><lon>$lon</lon>" }
            "<waypoint><identifier>$ident</identifier><type>$type</type><country-code />" +
                "${position.orEmpty()}</waypoint>"
        }
        val route = points.joinToString("") { (ident, type, _) ->
            "<route-point><waypoint-identifier>$ident</waypoint-identifier>" +
                "<waypoint-type>$type</waypoint-type><waypoint-country-code /></route-point>"
        }
        return ("<flight-plan xmlns=\"http://www8.garmin.com/xmlschemas/FlightPlan/v1\">" +
            "<waypoint-table>$table</waypoint-table><route>$route</route></flight-plan>")
            .encodeToByteArray()
    }

    private val lognes = Triple("LFPL", "AIRPORT", "48.821944 2.622778")
    private val koeln = Triple("EDDK", "AIRPORT", "50.865917 7.142744")

    /**
     * A name the navigator's parser cannot read, over its five characters or holding a character
     * it refuses, goes as a name of five, its last digits kept, with the position the file gives.
     * ForeFlight names the reporting point November 2 of EDDK `DKNOV2`, which a GPS 175's database
     * calls `DKN2`.
     */
    @Test
    fun `a stated name the navigator cannot read goes with its position`() {
        val route = RouteImporter.import(
            "r.fpl",
            fpl(
                lognes,
                Triple("DKNOV2", "INT", "50.89833 7.15332"),
                Triple("AB_C", "VOR", "49.5 4.5"),
                koeln,
            ),
        )
        assertEquals(
            listOf("LFPL", "DKNO2,N50539E007092", "ABC,N49300E004300", "EDDK"),
            route.identifiers,
        )
        // A GTN is sent the bare position, which it stores as a user waypoint.
        assertTrue(route.render(Profiles.GTN).contains(":F:N50539E007092:F:N49300E004300:"))
    }

    /** Two such names keep their own numbers, whichever comes first: November 2 stays 2. */
    @Test
    fun `stated names keep their own numbers`() {
        val route = RouteImporter.import(
            "r.fpl",
            fpl(
                lognes,
                Triple("DKNOV2", "INT", "50.89833 7.15332"),
                Triple("DKNOV1", "INT", "50.95332 7.18166"),
                koeln,
            ),
        )
        assertEquals(
            listOf("LFPL", "DKNO2,N50539E007092", "DKNO1,N50572E007109", "EDDK"),
            route.identifiers,
        )
    }

    /**
     * Navigation databases name their points with letters and digits alone, so a hyphenated name
     * is the file's own point on every model: a GPS 175 keeps it in the plan without the hyphen,
     * as the pilot's own names are, and the GTNs and the G1000 NXi are sent the position. The
     * import is the same for each, so a route imported for one model goes to another alike.
     */
    @Test
    fun `a hyphenated name is the file's own point on every model`() {
        val bytes = fpl(lognes, Triple("AB-CD", "INT", "49.5 4.5"), koeln)
        for (device in listOf(Profiles.GPS175, Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            val route = RouteImporter.import("r.fpl", bytes, device)
            assertEquals(
                listOf("LFPL", "ABCD,N49300E004300", "EDDK"),
                route.identifiers,
                device.name,
            )
        }
        // Imported for a GPS 175, the picker's model until a navigator answers, then sent to each.
        val route = RouteImporter.import("r.fpl", bytes)
        assertTrue(route.render(Profiles.GPS175).contains(":F:ABCD,N49300E004300:"))
        for (device in listOf(Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            assertTrue(route.render(device).contains(":F:N49300E004300:"), device.name)
        }
    }

    /**
     * A hyphenated name the file gives no position is refused on every model, an aerodrome's at
     * an end too: no database names a point so, and there is no position to send instead.
     */
    @Test
    fun `a hyphenated name with no position is refused`() {
        for (device in listOf(Profiles.GPS175, Profiles.GTN, Profiles.GTN_XI, Profiles.NXI)) {
            fun refusal(vararg points: Triple<String, String, String?>): Problem? {
                val thrown = runCatching { RouteImporter.import("r.fpl", fpl(*points), device) }
                return (thrown.exceptionOrNull() as? RouteParseException)?.problem
            }
            assertEquals(
                Problem.HyphenWithoutPosition("AB-CD"),
                refusal(lognes, Triple("AB-CD", "INT", null), koeln),
                device.name,
            )
            assertEquals(
                Problem.HyphenWithoutPosition("LF-A"),
                refusal(lognes, Triple("LF-A", "AIRPORT", null)),
                device.name,
            )
            // Refused for its hyphen whatever else is wrong with it: that refusal asks for a
            // position, which cures a name too long or holding another character as well.
            for (name in listOf("ABC-DEF", "A_B-C")) {
                assertEquals(
                    Problem.HyphenWithoutPosition(name),
                    refusal(lognes, Triple(name, "INT", null), koeln),
                    "$name on ${device.name}",
                )
            }
            assertEquals(
                Problem.HyphenWithoutPosition("LF-PLX"),
                refusal(lognes, Triple("LF-PLX", "AIRPORT", null)),
                device.name,
            )
        }
    }

    /** Folded to four capitals, such a name at an end still reads as no aerodrome. */
    @Test
    fun `a stated name folded to four capitals at an end stays a point`() {
        val route = RouteImporter.import("r.fpl", fpl(lognes, Triple("AB_CD", "INT", "49.5 4.5")))
        assertEquals(listOf("LFPL", "ABCD,N49300E004300"), route.identifiers)
        assertNull(route.arrival)
    }

    /** With no position to send it by, such a name is refused: cut, it names another point. */
    @Test
    fun `a stated name the navigator cannot read and no position is refused`() {
        val bytes = fpl(lognes, Triple("DKNOV2", "INT", null), koeln)
        assertEquals(Problem.StatedIdentTooLong("DKNOV2", 6, 5), problem("r.fpl", bytes))
    }

    /**
     * A position written out, as ForeFlight names one, with no position beside it, is refused:
     * cut to five characters, `CLM/270/10` would pass for a fix named `CLM27`.
     */
    @Test
    fun `a position written out with no position is refused`() {
        val bytes = fpl(lognes, Triple("CLM/270/10", "", null), koeln)
        assertEquals(Problem.BadIdentifier("CLM/270/10"), problem("r.fpl", bytes))
    }

    /** An aerodrome code longer than the navigator reads ends the route at its position. */
    @Test
    fun `an aerodrome code the navigator cannot read ends the route as a position`() {
        val strip = Triple("LF7712", "AIRPORT", "48.75 2.7")
        val route = RouteImporter.import("r.fpl", fpl(lognes, strip))
        assertEquals(listOf("LFPL", "L7712,N48450E002420"), route.identifiers)
        assertNull(route.arrival)
    }

    /** What a `.gfp` holds that this cannot send, each refused by name. */
    @Test
    fun `a gfp it cannot send is refused in the pilot's language`() {
        fun gfp(text: String) = (runCatching { Gfp.parse(text) }.exceptionOrNull() as? RouteParseException)?.problem

        // A GPS 175 imports this without the approach, which needs its aerodrome in an :AA:.
        assertEquals(Problem.ApproachWithoutArrival, gfp("FPN/RI:F:LFPL:F:PMN:F:LFPN:AP:I25R"))
        assertEquals(Problem.NotARunway("XYZ"), gfp("FPN/RI:DA:LFPL:R:XYZ:F:LFPL:F:PMN"))
        assertEquals(Problem.NotARunway("37"), gfp("FPN/RI:DA:LFPL:R:37:F:LFPL:F:PMN"))
        assertEquals(Problem.NotARunway("27X"), gfp("FPN/RI:F:LFPO:AA:LFPG:A:MOU9W.MOU(27X)"))
        assertEquals(Problem.NotARunway("(2-7)"), gfp("FPN/RI:F:LFPO:AA:LFPG:A:MOU9W.MOU(2-7)"))
        // Garmin's own direct leg, which is not an airway with no name.
        assertEquals(
            Problem.DirectLeg,
            gfp("FPN/RI:F:LFLL,N45435E005049..MANAK,N46128W000565.UT183.TIRAV,N46359W001234"),
        )
        // What it does read, it still reads.
        assertEquals(
            "FPN/RI:F:LFPO:F:LFPG:AA:LFPG:A:MOU9W.MOU(27R)",
            Gfp.parse("FPN/RI:F:LFPO:AA:LFPG:A:MOU9W.MOU(27R)").render(Profiles.GPS175),
        )
    }

    @Test
    fun `an empty departure procedure is no procedure`() {
        val route = Gfp.parse("FPN/RI:DA:KPDX:D::F:KPDX:F:KSEA")
        assertEquals("FPN/RI:F:KPDX:F:KSEA", route.render(Profiles.GPS175))
    }

    @Test
    fun `a gfp position is the wire form only`() {
        // Rendered for a GTN, which is sent a position bare.
        val route = Gfp.parse("FPN/RI:F:LFPL:F:N48492E002372:F:LFPK")
        assertTrue(route.render(Profiles.GTN).contains(":F:N48492E002372"))
        assertFalse(
            runCatching { Gfp.parse("FPN/RI:F:LFPL:F:48492N002372E:F:LFPK").render(Profiles.GTN) }
                .getOrNull().orEmpty().contains(":F:N48492E002372"),
            "a position in another order is not read as one",
        )
    }

    @Test
    fun `the route box splits on any space`() {
        assertEquals(
            listOf("LFPL", "PMN", "LFPK"),
            RouteParser.parse("LFPL PMN LFPK").identifiers,
        )
    }
}
