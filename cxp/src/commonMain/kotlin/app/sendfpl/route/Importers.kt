package app.sendfpl.route

import app.sendfpl.cxp.Arrival
import app.sendfpl.cxp.Coordinate
import app.sendfpl.cxp.Departure
import app.sendfpl.cxp.MAX_LATITUDE
import app.sendfpl.cxp.MAX_LONGITUDE
import app.sendfpl.cxp.Problem
import app.sendfpl.cxp.Profile
import app.sendfpl.cxp.Profiles
import app.sendfpl.cxp.RouteElement
import app.sendfpl.cxp.UserWaypoint
import app.sendfpl.cxp.Waypoint
import app.sendfpl.cxp.digits
import kotlin.math.abs
import kotlin.math.round

/**
 * Import a route from a file: a Garmin `.fpl`, GPX, KML, a flight simulator `.pln` or a SkyDemon
 * `.flightplan`, all XML, or a Garmin `.gfp`, which [Gfp] reads.
 *
 * The files agree about little but the positions, so each XML parser only says what its file
 * said, and [fromPoints] decides every identifier for all five, from the names [sendable] gives a
 * point no navigator reads by its own and [importFpl] a ForeFlight `INT` point. See [fold] and
 * [fitNames]. The XML is read by [parseXml], the same code on every platform.
 */
object RouteImporter {

    /**
     * Pick a parser from the file name, falling back to sniffing the root element.
     *
     * [device] sets how far a name is shortened. Every profile has the same caps today, but a name
     * cut to another model's cap would desynchronise its parser, so the cap is the profile's.
     */
    fun import(
        fileName: String?,
        bytes: ByteArray,
        device: Profile = Profiles.GPS175,
    ): ParsedRoute = read(fileName, bytes, device, null)

    /**
     * The route several files shared at once give, as SkyDemon shares a plan in five formats: the
     * first of [files] in the order of [routeFiles] that reads, or else the first one's refusal.
     * SkyDemon's `.gfp` lists the route's points and leaves out the alternate its `.fpl` and GPX
     * end with. So in a share its own `.flightplan` marks, the `.gfp` sets aside a last point the
     * others have beyond it, as after a destination and an alternate that both lack an ICAO code.
     */
    fun importShare(
        files: List<Pair<String?, ByteArray>>,
        device: Profile = Profiles.GPS175,
    ): ParsedRoute {
        require(files.isNotEmpty()) { "a share of no file" }
        fun file(ext: String) = files.firstOrNull { (name, _) -> extension(name) == ext }
        val length = file(".gfp")?.takeIf { file(".flightplan") != null }
            ?.let { (_, bytes) -> runCatching { Gfp.parse(bytes.decodeToString()) }.getOrNull() }
            ?.let { gfp -> listOfNotNull(gfp.departure, gfp.arrival).size + gfp.enroute.size }
        var refusal: RouteParseException? = null
        for (i in routeFiles(files.map { it.first })) {
            val (name, bytes) = files[i]
            try {
                return read(name, bytes, device, length)
            } catch (e: RouteParseException) {
                if (refusal == null) refusal = e
            }
        }
        throw checkNotNull(refusal)
    }

    /**
     * Which of several files shared at once hold a route, best first: each whose extension comes
     * in [parsers], in their order and ties in the share's, or else the first, for [import] to
     * sniff or refuse. Empty when there is none.
     */
    fun routeFiles(fileNames: List<String?>): List<Int> {
        val known = fileNames.indices.filter { order(fileNames[it]) < parsers.size }
        return known.sortedBy { order(fileNames[it]) }.ifEmpty { fileNames.indices.take(1) }
    }

    /**
     * [import]'s work, with the number of points the route has when a SkyDemon share's `.gfp` gives
     * it, which the readers of a file listing the alternate too take into account.
     */
    private fun read(
        fileName: String?,
        bytes: ByteArray,
        device: Profile,
        length: Int?,
    ): ParsedRoute {
        val parser = parsers.getOrNull(order(fileName))?.second ?: ::sniff
        return parser(bytes, device, length)
    }

    /** Where [fileName]'s extension stands in [parsers], or after them all for any other. */
    private fun order(fileName: String?): Int {
        val lower = fileName?.lowercase().orEmpty()
        val i = parsers.indexOfFirst { lower.endsWith(it.first) }
        return if (i < 0) parsers.size else i
    }

    /** [fileName]'s extension among the formats the importer reads, such as `.fpl`, or null. */
    fun extension(fileName: String?): String? = parsers.getOrNull(order(fileName))?.first

    /**
     * The parser of each file name extension, in the order a share of several files prefers them.
     * SkyDemon shares a plan in five formats. Its `.fpl` types each point, where its GPX gives names
     * and identifiers read by rules, and its `.flightplan` gives positions alone.
     */
    private val parsers: List<Pair<String, (ByteArray, Profile, Int?) -> ParsedRoute>> = listOf(
        ".fpl" to ::importFpl,
        ".gpx" to ::importGpx,
        ".pln" to { bytes, device, _ -> importPln(bytes, device) },
        ".flightplan" to { bytes, device, _ -> importSkyDemon(bytes, device) },
        ".gfp" to { bytes, _, _ -> Gfp.parse(decodeText(bytes)) },
        ".kml" to { bytes, device, _ -> importKml(bytes, device) },
    )

    /**
     * [bytes] as text, decoded as the XML reader decodes a document, so that a byte order mark
     * says UTF-16, as ForeFlight's file and a `.gfp` saved so have it. Bytes no XML decoding reads,
     * a UTF-8 character cut short among them, take the decoding that replaces what it cannot read.
     */
    private fun decodeText(bytes: ByteArray): String = try {
        decodeXml(bytes)
    } catch (e: XmlException) {
        bytes.decodeToString()
    }

    /** Recognise a file whose name has none of [parsers]' extensions by how it begins. */
    private fun sniff(bytes: ByteArray, device: Profile, length: Int?): ParsedRoute {
        val head = decodeText(bytes.copyOfRange(0, minOf(bytes.size, 512)))
        return when {
            // Not XML, so it is recognised by what it begins with rather than by a tag.
            head.trimStart('\uFEFF').startsWith("FPN/") -> Gfp.parse(decodeText(bytes))
            head.contains("<flight-plan") -> importFpl(bytes, device, length)
            head.contains("<gpx") -> importGpx(bytes, device, length)
            head.contains("<kml") -> importKml(bytes, device)
            head.contains("<SimBase.Document") || head.contains("<FlightPlan.FlightPlan") ->
                importPln(bytes, device)
            head.contains("<DivelementsFlightPlanner") -> importSkyDemon(bytes, device)
            // A zip, a KMZ or an export of several files, is a format of its own and not read here.
            // It is named rather than left to an XML error about a byte that is not a tag.
            bytes.size > 1 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() ->
                throw RouteParseException(
                    "this looks like a zip. Unzip it first, or export the route as one file",
                    Problem.ZipNotRoute,
                )
            else -> throw RouteParseException(
                "unrecognised file: expected a Garmin .fpl or .gfp, a .gpx, a .kml, a " +
                    "SkyDemon .flightplan, or a flight simulator .pln route",
                Problem.UnrecognisedFile,
            )
        }
    }

    /**
     * Garmin `.fpl` flight plan XML.
     *
     * ```xml
     * <flight-plan xmlns="http://www8.garmin.com/xmlschemas/FlightPlan/v1">
     *   <waypoint-table>…</waypoint-table>
     *   <route>
     *     <route-point><waypoint-identifier>KSFO</waypoint-identifier>…</route-point>
     *   </route>
     * </flight-plan>
     * ```
     *
     * The schema is Garmin's public format, not one recovered by reverse engineering: check it
     * against a Garmin Pilot export before trusting it. Namespaces are ignored, as exporters differ
     * on declaring one. [alignedTable] and [withoutAlternate] each close a way real files go wrong
     * in silence. [length] is the number of points the route has, when a SkyDemon share's `.gfp`
     * gives it, which sets aside one more, the alternate.
     */
    fun importFpl(
        bytes: ByteArray,
        device: Profile = Profiles.GPS175,
        length: Int? = null,
    ): ParsedRoute {
        val doc = parse(bytes)
        // The waypoint table holds the positions and types, as a route point states only its key.
        val table = all(doc, "waypoint").map { node ->
            TableEntry(
                WaypointKey(
                    text(node.child("identifier")),
                    text(node.child("type")),
                    text(node.child("country-code")),
                ),
                position(node.child("lat")?.textContent, node.child("lon")?.textContent),
            )
        }

        val points = all(doc, "route-point")
        val keys = points.map { node ->
            WaypointKey(
                text(node.child("waypoint-identifier")),
                text(node.child("waypoint-type")),
                text(node.child("waypoint-country-code")),
            )
        }
        val aligned = alignedTable(keys, table)
        val foreFlight = all(doc, "flight-data").isNotEmpty()
        val imported = points.mapIndexed { i, node ->
            val key = keys[i]
            val entry = aligned?.get(i) ?: lookUp(key, table)
            val at = position(node.child("lat")?.textContent, node.child("lon")?.textContent)
                ?: entry?.at
            // Exporters differ on which of the two types they fill in.
            val type = key.type ?: entry?.key?.type
            val kind = fplKind(type)
            val ident = key.ident
            if (ident == null && at == null) {
                throw RouteParseException(
                    "point ${i + 1} of ${points.size} has no identifier and no position, and " +
                        "this file's waypoint table does not line up with its route, so there " +
                        "is nothing to read there. Leaving the point out would give a shorter " +
                        "route that still looks right, so the file is refused instead"
                )
            }
            // ForeFlight types a position the pilot typed, or one it computed, empty, and names
            // it in its notation for it, `48,8N/2,9E` or `CLM/270/10`: the position written out.
            // Without the position beside it, the name cut to five would pass for a fix.
            if (kind == Kind.UNTYPED && ident != null && '/' in ident) {
                if (at == null) {
                    throw RouteParseException(
                        "\"$ident\" is a position written out, and the file gives no position",
                        Problem.BadIdentifier(ident),
                    )
                }
                return@mapIndexed ImportedPoint(null, null, at, Kind.UNTYPED)
            }
            // ForeFlight types `INT` a database's fix and a name it makes up alike, `MTEMO` for
            // Mont d'Est or `DER12` for the end of a runway, which no database holds and a GTN
            // locks. So with its position each is the file's own point, named as [fitted] says.
            if (foreFlight && type == "INT" && at != null && ident != null) {
                val name = fitted(fold(ident), device.waypointNameLen)
                return@mapIndexed ImportedPoint(name, null, at, Kind.UNTYPED, uncoded = true)
            }
            ImportedPoint(ident, ident, at, kind, mayBeDecorated = kind == Kind.USER)
        }
        if (imported.size < 2) {
            throw RouteParseException(
                "flight plan has fewer than two route points", Problem.TooFewPoints
            )
        }
        val kept = if (foreFlight) withoutHolds(imported) else imported
        val named = all(doc, "route-name").firstOrNull()?.textContent
        val route = withoutAlternate(ownPoints(kept, doc), named).upTo(length)
        return fromPoints(withUncodedEnds(route, named), device)
    }

    /**
     * [points] without the racetracks ForeFlight draws for holds. It writes a hold the pilot lays
     * on a fix as the racetrack's points, `Hold-Loc-0` and up, and an approach's hold in lieu of a
     * procedure turn as `H-01` and up, each typed empty, between two copies of the fix. A
     * navigator flies a hold from its own pages, where these points would be legs, and a GTN would
     * store each as a user waypoint. So a run of them between two copies of one point, as
     * [sameFix] reads them, goes with the second copy, and the first is marked
     * [ImportedPoint.holdsHere] for the route's note. A run anywhere else stays, as the file's own
     * points. A file that is a hold alone is left one place, which [fromPoints] refuses.
     */
    private fun withoutHolds(points: List<ImportedPoint>): List<ImportedPoint> {
        val out = mutableListOf<ImportedPoint>()
        var i = 0
        while (i < points.size) {
            if (!isRacetrack(points[i])) {
                out += points[i++]
                continue
            }
            var end = i
            while (end < points.size && isRacetrack(points[end])) end++
            val fix = out.lastOrNull()
            val after = points.getOrNull(end)
            if (fix != null && after != null && sameFix(fix, after)) {
                out[out.lastIndex] = fix.copy(holdsHere = true)
                i = end + 1
            } else {
                out += points.subList(i, end)
                i = end
            }
        }
        return out
    }

    /**
     * Whether [a] and [b] are one place, as the two copies of a hold's fix are, typed alike or not:
     * an arrival ending at an approach's first fix gives it `INT`, and the approach empty.
     */
    private fun sameFix(a: ImportedPoint, b: ImportedPoint) = a.at != null && a.at == b.at

    private fun isRacetrack(point: ImportedPoint) = point.kind == Kind.UNTYPED &&
        point.at != null && point.stated?.let(RACETRACK::matches) == true

    /** ForeFlight's names for a racetrack's points: a hold's, then an approach's hold in lieu. */
    private val RACETRACK = Regex("""Hold-Loc-\d+|H-\d+""")

    /**
     * [points] without SD-VFR's decorated form, [DECORATED_AIRPORT], unless the file has SD-VFR's
     * shape: every point `USER WAYPOINT`, its aerodromes included. A file that types any point
     * otherwise names an aerodrome `AIRPORT`, as SkyDemon's does, and so does ForeFlight's, which
     * its `<flight-data>` marks, even in a route of the pilot's own waypoints alone. A `USER
     * WAYPOINT` at an end of either stays a point, `HOME` or `FERME1` alike.
     */
    private fun ownPoints(points: List<ImportedPoint>, doc: XmlElement): List<ImportedPoint> {
        if (points.all { it.kind == Kind.USER } && all(doc, "flight-data").isEmpty()) return points
        return points.map { it.copy(mayBeDecorated = false) }
    }

    /**
     * The list without a last element beyond [length], the alternate a SkyDemon share's `.gfp`
     * leaves out, or the list as it is.
     */
    private fun <T> List<T>.upTo(length: Int?): List<T> =
        if (length != null && size == length + 1) dropLast(1) else this

    /** An element's text, or null when it is missing or empty. */
    private fun text(node: XmlElement?): String? = node?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The `<waypoint-table>` in route order, or null when the file does not line up.
     *
     * A key does not always tell two points apart: SkyDemon 3.16.x writes `<identifier />` for
     * every `INT`, and two reporting points called D in one country share one. Every sample lists
     * one entry per route point, in route order, but the format does not promise it, so the lists
     * must be the same length and every route point must be able to mean the entry at its index.
     */
    private fun alignedTable(keys: List<WaypointKey>, table: List<TableEntry>): List<TableEntry>? {
        if (table.size != keys.size) return null
        if (keys.indices.any { !keys[it].canMean(table[it].key) }) return null
        return table
    }

    /**
     * The entry a route point names by its key, in a table that does not line up. Entries it could
     * mean at two places leave nothing to choose by, so the file is refused rather than given
     * either position.
     */
    private fun lookUp(key: WaypointKey, table: List<TableEntry>): TableEntry? {
        if (key.ident == null) return null
        val candidates = table.filter { key.canMean(it.key) }
        val places = candidates.map { it.at }.distinct()
        if (places.size > 1) {
            throw RouteParseException(
                "the waypoint table gives \"${key.ident}\" ${places.size} positions and does not " +
                    "line up with the route, so which one a route point means cannot be told"
            )
        }
        return candidates.firstOrNull()
    }

    /**
     * Drop a trailing alternate, where the file's own route name, read by [ends], says the
     * destination is the point before it, or says the destination has no ICAO code, the point
     * before is no aerodrome and the last is one with a code.
     *
     * SkyDemon appends the alternate, which can be any aerodrome, as one more point: EDFC to EDDW
     * with EDWH as the alternate ends `EDDW`, `EDWH` under `<route-name>EDFC EDDW</route-name>`,
     * and an alternate with no ICAO code is a `USER WAYPOINT` named after it, `FERME1`. A flight
     * from LFPL to a destination with no ICAO code ends `MISC1`, `LFPM` under `LFPL ZZZZ`, where an
     * alternate with no code is a user waypoint like the destination, and stays. Only a file that
     * contradicts itself this way is touched.
     */
    private fun withoutAlternate(
        points: List<ImportedPoint>,
        routeName: String?,
    ): List<ImportedPoint> {
        if (points.size < 3) return points
        val destination = ends(routeName)?.second ?: return points
        val before = points[points.size - 2]
        val last = points.last()
        val named = before.stated?.trim()?.uppercase() == destination
        val coded = last.kind == Kind.AIRPORT && last.stated?.trim()
            ?.let { it.length == ICAO_AERODROME_LEN && it.all { c -> c in 'A'..'Z' } } == true
        val uncoded = destination == NO_ICAO_CODE && before.kind != Kind.AIRPORT && coded
        if (!named && !uncoded) return points
        // Both cannot be the destination, and if the file says they are it is saying nothing.
        if (last.stated?.trim()?.uppercase() == destination) return points
        return points.dropLast(1)
    }

    /**
     * Mark each end the route name calls ZZZZ, no ICAO code, [ImportedPoint.uncoded]. SkyDemon
     * names a destination with no ICAO code `MISC1`, after its name with a number, or by the
     * pilot's own identifier, which can be `HOME`, under `<route-name>LFPL ZZZZ</route-name>`.
     */
    private fun withUncodedEnds(
        points: List<ImportedPoint>,
        routeName: String?,
    ): List<ImportedPoint> {
        val (first, last) = ends(routeName) ?: return points
        return points.mapIndexed { i, p ->
            val end = when (i) {
                0 -> first
                points.lastIndex -> last
                else -> null
            }
            if (end == NO_ICAO_CODE) p.copy(uncoded = true) else p
        }
    }

    /**
     * The departure and the destination a route name gives in upper case, as SkyDemon writes it,
     * `LFPL LFPK`, or null for a name of another shape: SD-VFR's is one word, and a name of three
     * or more need not end with the destination.
     */
    private fun ends(routeName: String?): Pair<String, String>? {
        val words = routeName?.trim()?.uppercase()?.split(WHITESPACE) ?: return null
        return if (words.size == 2) words[0] to words[1] else null
    }

    /** What a flight plan names an aerodrome with no ICAO code, ICAO Doc 4444's ZZZZ. */
    private const val NO_ICAO_CODE = "ZZZZ"

    /**
     * GPX route: `<rte>` with `<rtept name="…">` or a `<name>` child. An unnamed point has the
     * schema's mandatory `lat`/`lon`, so it is kept as a coordinate.
     *
     * Only the first `<rte>` is read, as splicing several would give a journey nobody planned, and
     * a file with none falls back to its `<wpt>` list. `<trk>` is never read: a track is the trail
     * an aircraft flew. SkyDemon's richer points are read by [skyDemonPoint], and [length] is
     * [importFpl]'s.
     */
    fun importGpx(
        bytes: ByteArray,
        device: Profile = Profiles.GPS175,
        length: Int? = null,
    ): ParsedRoute {
        val doc = parse(bytes)
        val skyDemon = isSkyDemon(doc)
        val route = all(doc, "rte").firstOrNull()
        if (route == null && skyDemon) refuseWaypointLibrary(doc)
        var points = route?.descendants("rtept") ?: all(doc, "wpt")
        if (skyDemon && route != null) points = withoutSkyDemonAlternate(route, points)
        points = points.upTo(length)
        val imported = points.mapNotNull { node ->
            val label = node.attribute("name").takeIf { it.isNotBlank() }
                ?: node.child("name")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            val at = position(node.attribute("lat"), node.attribute("lon"))
            if (label == null && at == null) return@mapNotNull null
            // SkyDemon puts an identifier in `<sym>` only inside a route.
            if (skyDemon && route != null) skyDemonPoint(node, label, at)
            else ImportedPoint(label, null, at, Kind.UNTYPED)
        }
        if (imported.size < 2) {
            throw RouteParseException("GPX route has fewer than two points", Problem.TooFewPoints)
        }
        return fromPoints(imported, device)
    }

    /**
     * Drop the alternate SkyDemon ends a route with: a point after the one the route's name ends
     * with, as SkyDemon names a route after its two ends, `Lognes Emerainville - Coulommiers
     * Voisins`, and only the alternate follows the destination. The alternate is an aerodrome, so
     * it has a name. The route's name gives an end as SkyDemon names any point: by its name, else
     * its identifier, else its position, `Lognes Emerainville - N484550 E0024018`.
     */
    private fun withoutSkyDemonAlternate(
        route: XmlElement,
        points: List<XmlElement>,
    ): List<XmlElement> {
        if (points.size < 3) return points
        fun text(node: XmlElement, tag: String) = node.child(tag)?.textContent?.trim().orEmpty()
        val title = text(route, "name")
        fun named(node: XmlElement): Boolean {
            val name = text(node, "name").ifEmpty { text(node, "sym") }
            if (name.isNotEmpty() && title.endsWith(" - $name")) return true
            val at = position(node.attribute("lat"), node.attribute("lon")) ?: return false
            return namesPosition(title.substringAfterLast(" - ", ""), at)
        }
        val last = points.last()
        // A title that names the last point too may name it, as the destination.
        if (text(last, "name").isEmpty() || !named(points[points.size - 2]) || named(last)) {
            return points
        }
        return points.dropLast(1)
    }

    /**
     * Whether [text] is SkyDemon's name for a position near [at], in the format its pilot chose,
     * `N484550 E0024018`, `N4845.83 E00240.30` or `48.764,2.672`, with the separators of the
     * device's language, to within the format's last digit.
     */
    private fun namesPosition(text: String, at: Coordinate): Boolean {
        fun number(s: String) = s.replace(',', '.').toDouble()
        fun near(lat: Double, lon: Double, unit: Double) =
            abs(lat - at.lat) <= unit && abs(lon - at.lon) <= unit
        SKYDEMON_DMS.matchEntire(text)?.destructured?.let { (ns, d, m, s, ew, d2, m2, s2) ->
            val lat = number(d) + number(m) / 60 + number(s) / 3600
            val lon = number(d2) + number(m2) / 60 + number(s2) / 3600
            return near(if (ns == "S") -lat else lat, if (ew == "W") -lon else lon, 1.0 / 3600)
        }
        SKYDEMON_DM.matchEntire(text)?.destructured?.let { (ns, d, m, ew, d2, m2) ->
            val lat = number(d) + number(m) / 60
            val lon = number(d2) + number(m2) / 60
            return near(if (ns == "S") -lat else lat, if (ew == "W") -lon else lon, 0.01 / 60)
        }
        SKYDEMON_DEGREES.matchEntire(text)?.destructured?.let { (lat, lon) ->
            return near(number(lat), number(lon), 0.001)
        }
        return false
    }

    /** SkyDemon's three formats for a position: [namesPosition]'s. */
    private val SKYDEMON_DMS = Regex("""([NS])(\d{2})(\d{2})(\d{2}) ([EW])(\d{3})(\d{2})(\d{2})""")
    private val SKYDEMON_DM =
        Regex("""([NS])(\d{2})(\d{2}[.,]\d{2}) ([EW])(\d{3})(\d{2}[.,]\d{2})""")
    private val SKYDEMON_DEGREES = Regex("""(-?\d{1,2}[.,]\d{3})[;,](-?\d{1,3}[.,]\d{3})""")

    /** SkyDemon's GPX extension namespace. */
    private const val SKYDEMON_GPX_NS = "http://www.skydemon.aero/gpxextensions"

    /**
     * Whether SkyDemon wrote this GPX: it declares SkyDemon's namespace, as every route export
     * sampled does, or its `creator` names SkyDemon, for an export with no extensions.
     */
    private fun isSkyDemon(root: XmlElement): Boolean {
        if (root.prefixOf(SKYDEMON_GPX_NS) != null) return true
        return root.attribute("creator").startsWith("SkyDemon", ignoreCase = true)
    }

    /**
     * A SkyDemon `<rtept>`.
     *
     * ```xml
     * <rtept lat="50.948610" lon="4.391944">
     *   <name>GRIMBERGEN / Lint</name>
     *   <sym>EBGB</sym>
     *   <extensions><skd:level type="A" value="1300" /></extensions>
     * </rtept>
     * ```
     *
     * `<sym>` is the database identifier, `EBGB` or `NIK` for the VOR named "Nicky", but only in a
     * SkyDemon route: elsewhere, SkyDemon's waypoint library included, it is a symbol such as
     * `GreenFlag`. A point with no `<sym>`, such as an unlicensed strip, stays untyped. `WP - `
     * marks a waypoint the pilot invented, so the point is [Kind.USER], and the prefix goes so that
     * `WP - Kapelle-op-den-Bos` becomes `KAPEL` rather than `WPKAP`.
     *
     * A `<sym>` with an empty `<name />` is an identifier SkyDemon gives no name, and it is not
     * taken for a database point: it stays untyped, a name with its position. The one sampled, the
     * reporting point `D` north of Antwerp, is in none of the navigator databases it was looked
     * for in, and a GTN sent a name it cannot place locks the point, where a bare position becomes
     * a user waypoint. Every `<sym>` sampled with a name, an aerodrome or a VOR, is in them. A
     * GPS 175 is sent the same string either way.
     *
     * An aerodrome with no ICAO code has its local identifier in `<sym>`, which no navigator holds
     * when it is longer than [DATABASE_IDENT_LEN]: such a point goes by its name, as one with no
     * `<sym>` does.
     */
    private fun skyDemonPoint(node: XmlElement, label: String?, at: Coordinate?): ImportedPoint {
        val sym = node.child("sym")?.textContent?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= DATABASE_IDENT_LEN }
        if (sym != null) {
            return if (label != null) ImportedPoint(label, sym, at, Kind.DATABASE)
            else ImportedPoint(sym, null, at, Kind.UNTYPED)
        }
        if (label != null && label.startsWith(USER_WAYPOINT_PREFIX, ignoreCase = true)) {
            return ImportedPoint(label.drop(USER_WAYPOINT_PREFIX.length).trim(), null, at, Kind.USER)
        }
        return ImportedPoint(label, null, at, Kind.UNTYPED)
    }

    private const val USER_WAYPOINT_PREFIX = "WP - "

    /** The longest identifier in a navigator database, ARINC 424's five characters for a fix. */
    private const val DATABASE_IDENT_LEN = 5

    /**
     * Refuse a SkyDemon waypoint library, `Name.userwaypoints.gpx`, which is places and not a
     * route: `<wpt>` elements and no `<rte>`, with `<identifier />` and `<category />` in their
     * `<extensions>`. The `<wpt>` fallback would read it as a route in alphabetical order. The
     * extensions decide, not the file name, which a share can lose.
     */
    private fun refuseWaypointLibrary(doc: XmlElement) {
        val library = all(doc, "wpt").any { node ->
            val extensions = node.descendants("extensions").firstOrNull()
            extensions != null &&
                (extensions.child("identifier") != null || extensions.child("category") != null)
        }
        if (library) {
            throw RouteParseException(
                "this is a SkyDemon waypoint library, not a route. It is a set of places with no " +
                    "order to fly them in. Open a route instead, or plan one through these points " +
                    "in SkyDemon and export that",
                Problem.WaypointLibrary,
            )
        }
    }

    /**
     * SkyDemon's own `.flightplan`, which is positions and nothing else.
     *
     * ```xml
     * <DivelementsFlightPlanner>
     *   <Aircraft … />
     *   <PrimaryRoute CourseType="GreatCircle" Start="N495619.90 E0090345.20" Rules="Vfr">
     *     <RhumbLineRoute To="N495837.00 E0090308.00" Level="MSL" LevelChange="B" />
     *     <Alternate      To="N530408.65 E0081848.55" Level="MSL" LevelChange="B" />
     *     <ReferencedAirfields />
     *   </PrimaryRoute>
     * </DivelementsFlightPlanner>
     * ```
     *
     * No point has an identifier or a name: `<ReferencedAirfields />` is empty in every recent
     * sample, `<WaypointNameHints>` appears only in an old one, and SkyDemon looks names up by
     * position when it loads the file. So every point arrives as a bare position, and the GPX
     * export carries the names. `<Alternate>` is not a leg, and a second `<Route>` is not spliced
     * on.
     */
    fun importSkyDemon(bytes: ByteArray, device: Profile = Profiles.GPS175): ParsedRoute {
        val doc = parse(bytes)
        val route = all(doc, "PrimaryRoute").firstOrNull() ?: all(doc, "Route").firstOrNull()
            ?: throw RouteParseException("this SkyDemon file holds no route", Problem.TooFewPoints)
        val positions = buildList {
            add(route.attribute("Start"))
            route.descendants("RhumbLineRoute").forEach { add(it.attribute("To")) }
        }
        val imported = positions.mapIndexed { i, text ->
            // Refused rather than skipped: a route short of a leg still looks like a route.
            val at = divelementsPosition(text) ?: throw RouteParseException(
                "point ${i + 1} of this SkyDemon route is at \"$text\", which is not a hemisphere " +
                    "letter followed by degrees, minutes and seconds",
                Problem.UnreadablePosition(text),
            )
            ImportedPoint(null, null, at, Kind.UNTYPED)
        }
        if (imported.size < 2) {
            throw RouteParseException(
                "this SkyDemon route has fewer than two points", Problem.TooFewPoints
            )
        }
        return fromPoints(imported, device).copy(fromSkyDemonFlightplan = true)
    }

    /**
     * A `.flightplan` position, `N495619.90 E0090345.20`: a hemisphere letter, then degrees (two
     * for a latitude, three for a longitude), minutes and seconds run together, the fractional
     * seconds optional. Either half may come first, and each appears once.
     */
    private fun divelementsPosition(text: String?): Coordinate? {
        val tokens = text?.trim()?.split(WHITESPACE)?.filter { it.isNotEmpty() } ?: return null
        if (tokens.size != 2) return null
        var lat: Double? = null
        var lon: Double? = null
        for (token in tokens) {
            val latMatch = DIVELEMENTS_LAT.matchEntire(token)
            val lonMatch = DIVELEMENTS_LON.matchEntire(token)
            when {
                latMatch != null && lat == null -> lat = dms(latMatch)
                lonMatch != null && lon == null -> lon = dms(lonMatch)
                // Neither half matched, or the same half twice.
                else -> return null
            }
        }
        return coordinate(lat, lon)
    }

    /** Degrees, minutes and seconds from a `.flightplan` or `.pln` match, signed by hemisphere. */
    private fun dms(m: MatchResult): Double {
        val (hemisphere, degrees, minutes, seconds) = m.destructured
        val min = minutes.toDouble()
        val sec = seconds.toDoubleOrNull() ?: throw unreadable(m.value)
        // Sixty stays legal: SD-VFR writes `8' 60.00"` where its rounding carries.
        if (min > 60 || sec > 60) throw unreadable(m.value)
        val value = degrees.toDouble() + min / 60 + sec / 3600
        return if (hemisphere == "S" || hemisphere == "W") -value else value
    }

    private val DIVELEMENTS_LAT = Regex("""^([NS])(\d{2})(\d{2})(\d{2}(?:\.\d+)?)$""")
    private val DIVELEMENTS_LON = Regex("""^([EW])(\d{3})(\d{2})(\d{2}(?:\.\d+)?)$""")

    /**
     * KML: every `<Placemark>` holding a `<Point>`, in document order, unless the document has
     * exactly one `<LineString>` whose vertices match the placemarks one for one, which then
     * decides the order. See [orderByPath].
     */
    fun importKml(bytes: ByteArray, device: Profile = Profiles.GPS175): ParsedRoute {
        val doc = parse(bytes)
        val imported = all(doc, "Placemark").mapNotNull { node ->
            val point = node.descendants("Point").firstOrNull() ?: return@mapNotNull null
            val at = kmlPoint(point.child("coordinates")?.textContent)
            val label = node.child("name")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            if (label == null && at == null) null else ImportedPoint(label, null, at, Kind.UNTYPED)
        }
        if (imported.size < 2) {
            throw RouteParseException("KML has fewer than two placemarks", Problem.TooFewPoints)
        }

        val lines = all(doc, "LineString")
        val path = lines.singleOrNull()?.let { coordinates(it.child("coordinates")?.textContent) }
        return fromPoints(path?.let { orderByPath(imported, it) } ?: imported, device)
    }

    /**
     * Microsoft Flight Simulator `.pln`.
     *
     * ```xml
     * <ATCWaypoint id="LFPL">
     *   <ATCWaypointType>Airport</ATCWaypointType>
     *   <WorldPosition>N48° 49' 19.00",E002° 37' 22.00",+001500.00</WorldPosition>
     *   <ICAO><ICAOIdent>LFPL</ICAOIdent></ICAO>
     * </ATCWaypoint>
     * ```
     *
     * `id` is the exporter's label, at most ten letters and digits, and `<ICAOIdent>` the
     * identifier the simulator's database knows. `<DepartureID>`/`<DestinationID>` repeat the ends
     * of the waypoint list and are not read.
     */
    fun importPln(bytes: ByteArray, device: Profile = Profiles.GPS175): ParsedRoute {
        val imported = all(parse(bytes), "ATCWaypoint").mapNotNull { node ->
            val label = node.attribute("id").trim().takeIf { it.isNotEmpty() }
            val stated = node.child("ICAO")?.child("ICAOIdent")
                ?.textContent?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
            val at = worldPosition(node.child("WorldPosition")?.textContent)
            val kind = plnKind(node.child("ATCWaypointType")?.textContent?.trim())
            if (label == null && stated == null && at == null) null
            else ImportedPoint(label, stated, at, kind)
        }
        if (imported.size < 2) {
            throw RouteParseException(
                "flight plan has fewer than two waypoints", Problem.TooFewPoints
            )
        }
        return fromPoints(imported, device)
    }

    /**
     * What a file said a point is. [UNTYPED] means the file could not say, as GPX and KML cannot,
     * and is not [USER]: only a [USER] name loses SD-VFR's route position suffix in [baseIdent],
     * and [USER] outranks [UNTYPED] where two points collapse into one.
     */
    private enum class Kind { AIRPORT, DATABASE, USER, UNTYPED }

    /** A point as a file gave it to us. */
    private data class ImportedPoint(
        /**
         * The rawest thing the file called this point, free text, accents and all, until
         * [sendable], or [importFpl] for a ForeFlight `INT` point, gives it the name it goes under.
         */
        val label: String?,
        /** An identifier the file asserts a database knows. Never invented here. */
        val stated: String?,
        val at: Coordinate?,
        val kind: Kind,
        /** Whether this may be an aerodrome SD-VFR decorated: see [DECORATED_AIRPORT]. */
        val mayBeDecorated: Boolean = false,
        /**
         * Whether the file says this end has no ICAO code, as `ZZZZ` in a route name, or names it
         * by a code no navigator reads ([sendable]), or gives it as its own point, as ForeFlight
         * gives an `INT` point ([importFpl]): such an end is an aerodrome only when typed
         * `AIRPORT`, as [airport] says.
         */
        val uncoded: Boolean = false,
        /** Whether ForeFlight drew a hold here, the racetrack [withoutHolds] left out. */
        val holdsHere: Boolean = false,
    )

    /**
     * What Garmin's schema keys a `<waypoint-table>` entry by, and a `<route-point>` refers to it
     * by: identifier, type and country code together. A field the file leaves empty is null.
     */
    private data class WaypointKey(val ident: String?, val type: String?, val country: String?) {
        /**
         * Whether a route point with this key can mean [entry]: the same identifier unless the
         * point states none, and the same type and country code where both state one.
         */
        fun canMean(entry: WaypointKey): Boolean =
            (ident == null || ident.equals(entry.ident, ignoreCase = true)) &&
                agree(type, entry.type) && agree(country, entry.country)

        private fun agree(a: String?, b: String?) =
            a == null || b == null || a.equals(b, ignoreCase = true)
    }

    /** A `<waypoint-table>` entry: what the route points refer back to. */
    private data class TableEntry(val key: WaypointKey, val at: Coordinate?)

    /** The `.fpl` type that means "this name is not in any database". */
    private const val USER_WAYPOINT = "USER WAYPOINT"

    private fun fplKind(type: String?): Kind = when {
        type == null -> Kind.UNTYPED
        USER_WAYPOINT.equals(type.trim(), ignoreCase = true) -> Kind.USER
        "AIRPORT".equals(type.trim(), ignoreCase = true) -> Kind.AIRPORT
        else -> Kind.DATABASE
    }

    private fun plnKind(type: String?): Kind = when (type?.lowercase()) {
        "airport" -> Kind.AIRPORT
        "user" -> Kind.USER
        null, "", "none" -> Kind.UNTYPED
        else -> Kind.DATABASE
    }

    /**
     * Positions are rounded to six decimal places, a tenth of a metre, so that a point two files
     * write differently lands on the same side of a wire boundary: SD-VFR's `.pln` gives 2°34'15"
     * and its `.fpl` 2.5708333333333, just below it.
     */
    private const val POSITION_SCALE = 1_000_000.0

    /** A position from its two halves as a file writes them, or null if the file gives none. */
    private fun position(lat: String?, lon: String?): Coordinate? {
        val y = lat?.trim().orEmpty()
        val x = lon?.trim().orEmpty()
        if (y.isEmpty() && x.isEmpty()) return null
        return coordinate(y.toDoubleOrNull() ?: throw unreadable(y), x.toDoubleOrNull() ?: throw unreadable(x))
    }

    /** A stated position that does not read, which is refused rather than dropped. */
    private fun unreadable(text: String) = RouteParseException(
        "this file gives a position, \"$text\", that cannot be read",
        Problem.UnreadablePosition(text),
    )

    /**
     * A position, bounded and quantised, or null when the file gives none. Every reader builds one
     * through this. One off the earth is refused rather than dropped, as a route short of a point
     * still looks like a route. So is NaN: `toDoubleOrNull` reads it, it passes every range test,
     * and it would encode as zero degrees.
     */
    private fun coordinate(lat: Double?, lon: Double?): Coordinate? {
        val y = lat ?: return null
        val x = lon ?: return null
        if (y.isNaN() || x.isNaN()) {
            throw RouteParseException(
                "this file gives a position that is not a number", Problem.PositionNotANumber
            )
        }
        if (y < -MAX_LATITUDE || y > MAX_LATITUDE || x < -MAX_LONGITUDE || x > MAX_LONGITUDE) {
            throw RouteParseException(
                "this file gives a position at $y, $x, which is off the earth",
                Problem.PositionOffEarth(y, x),
            )
        }
        return Coordinate(quantise(y), quantise(x))
    }

    private fun quantise(v: Double) = round(v * POSITION_SCALE) / POSITION_SCALE

    /**
     * A `<Point>`'s `<coordinates>`: one `longitude,latitude[,altitude]` tuple, or null when the
     * file writes none. SD-VFR ends it with a comma, and a space after a comma cannot be read as
     * anything else in a single tuple. Anything else is refused: a decimal comma read short lands
     * in range somewhere else, and a placemark that lost its position would go out as a bare name.
     */
    private fun kmlPoint(text: String?): Coordinate? {
        val written = text?.trim().orEmpty()
        if (written.isEmpty()) return null
        val fields = written.removeSuffix(",").split(',')
        if (fields.size !in 2..3) throw unreadable(written)
        val numbers = fields.map { it.trim().toDoubleOrNull() ?: throw unreadable(written) }
        return coordinate(numbers[1], numbers[0])
    }

    /**
     * A `<LineString>`'s `<coordinates>`. OGC KML separates `longitude,latitude[,altitude]` tuples
     * with whitespace and SD-VFR with nothing, so a single token is read in threes. Pairs with no
     * altitude run together the same way, legal KML that nothing appears to write, are refused
     * when they do not divide into threes, and otherwise misread into a path that matches no
     * placemark, so it orders nothing.
     */
    private fun coordinates(text: String?): List<Coordinate> {
        val tokens = text?.trim()?.split(WHITESPACE)?.filter { it.isNotEmpty() } ?: return emptyList()
        if (tokens.isEmpty()) return emptyList()
        val tuples = if (tokens.size > 1) {
            tokens.map { it.split(',').filter { field -> field.isNotBlank() } }
        } else {
            val fields = tokens[0].split(',').filter { it.isNotBlank() }
            if (fields.size > 3 && fields.size % 3 != 0) {
                throw RouteParseException(
                    "a KML coordinate list of ${fields.size} numbers with no spaces in it is not " +
                        "a whole number of longitude, latitude and altitude triples"
                )
            }
            fields.chunked(3)
        }
        return tuples.mapNotNull { tuple ->
            if (tuple.size < 2) return@mapNotNull null
            val x = tuple[0].trim().let { it.toDoubleOrNull() ?: throw unreadable(it) }
            val y = tuple[1].trim().let { it.toDoubleOrNull() ?: throw unreadable(it) }
            // [coordinate] checks the range too, but cannot say that the grouping failed.
            if (y < -MAX_LATITUDE || y > MAX_LATITUDE || x < -MAX_LONGITUDE || x > MAX_LONGITUDE) {
                throw RouteParseException(
                    "a KML coordinate does not read as longitude, latitude: $x, $y is off the earth"
                )
            }
            coordinate(y, x)
        }
    }

    /**
     * A `.pln` `<WorldPosition>`, `N48° 49' 19.00",E002° 37' 22.00",+001500.00`, matched by
     * hemisphere letter and loosely on the degree sign, which is written several ways, or null
     * when the file writes none. Written, it needs one latitude and one longitude in degrees,
     * minutes and seconds, or it is refused. The altitude is ignored.
     */
    private fun worldPosition(text: String?): Coordinate? {
        val written = text?.trim().orEmpty()
        if (written.isEmpty()) return null
        val halves = DMS.findAll(written).toList()
        val lat = halves.singleOrNull { it.groupValues[1] == "N" || it.groupValues[1] == "S" }
        val lon = halves.singleOrNull { it.groupValues[1] == "E" || it.groupValues[1] == "W" }
        if (halves.size != 2 || lat == null || lon == null) throw unreadable(written)
        return coordinate(dms(lat), dms(lon))
    }

    private val DMS = Regex("([NSEW])\\s*(\\d+)[^0-9]+(\\d+)'\\s*([0-9.]+)\"")

    private val WHITESPACE = Regex("\\s+")

    /**
     * Placemarks in path order, or null unless the path has one vertex per placemark, each at the
     * same coordinate as a distinct placemark. Two placemarks at one place, as on a circuit that
     * passes a landmark twice, take two vertices and stay distinct.
     */
    private fun orderByPath(points: List<ImportedPoint>, path: List<Coordinate>): List<ImportedPoint>? {
        if (path.size != points.size) return null
        val remaining = points.toMutableList()
        return path.map { vertex ->
            val i = remaining.indexOfFirst { it.at == vertex }
            if (i < 0) return null
            remaining.removeAt(i)
        }
    }

    /**
     * Fold a free text label into the alphabet an identifier may use: a letter with marks becomes
     * the letter under them, through [FOLD], anything else but an ASCII letter or digit goes, and
     * the rest is upper case. `L'obélisque` becomes `LOBELISQUE`.
     *
     * SD-VFR's `.fpl` identifier is the first five characters of this fold, its `.pln` id the
     * first ten and its GPX and KML names the label itself, so truncating any of them to the
     * navigator's cap gives the same name.
     */
    private fun fold(text: String?): String {
        if (text == null) return ""
        return buildString {
            for (c in spellOut(text)) {
                when (c) {
                    in 'A'..'Z', in '0'..'9' -> append(c)
                    in 'a'..'z' -> append(c.uppercaseChar())
                    else -> FOLD[c]?.let { append(it) }
                }
            }
        }
    }

    /**
     * Spell out the letters a decomposition leaves whole, which [fold] would delete: `Cœuvres`
     * would fold to `CUVRES`. `ß` and `ẞ` become `ss` and `SS`, so `Großenhain` folds to
     * `GROSSENHAIN`. Which way SD-VFR spells these is unconfirmed, as no sample holds one, and this
     * follows the usual transliteration.
     */
    private fun spellOut(text: String): String {
        if (text.none { it in LIGATURES }) return text
        return buildString {
            for (c in text) append(LIGATURES[c] ?: c.toString())
        }
    }

    private val LIGATURES = mapOf(
        'Æ' to "AE", 'æ' to "ae", 'Œ' to "OE", 'œ' to "oe",
        'Ø' to "O", 'ø' to "o", 'Ł' to "L", 'ł' to "l",
        'Đ' to "D", 'đ' to "d", 'Ð' to "D", 'ð' to "d",
        'Þ' to "TH", 'þ' to "th", 'ẞ' to "SS", 'ß' to "ss", 'ı' to "i",
    )

    /**
     * An aerodrome identifier an exporter has decorated, four ICAO letters and up to two more:
     * SD-VFR's `.fpl` names a user waypoint with five characters of its label, plus a sequence
     * number en route, so Lognes (`LFPL`) is `LFPLL`. Inferred from that file alone, so applied
     * only to a `.fpl` user waypoint at an end of the route, in a file of SD-VFR's shape
     * ([ownPoints]): a GPX's `Strip` would become `STRI`.
     */
    private val DECORATED_AIRPORT = Regex("^([A-Z]{4})[A-Z0-9]{0,2}$")

    /**
     * The aerodrome identifier a label starts with, `LFPL LOGNES EMERAINVILLE` or `KSFO`: a first
     * word of four capital letters as the file writes it, so that `Home` and `Parc Astérix` stay
     * points.
     */
    private fun icaoWord(label: String?): String? {
        val first = label?.trim()?.split(WHITESPACE)?.firstOrNull() ?: return null
        return first.takeIf { it.length == ICAO_AERODROME_LEN && it.all { c -> c in 'A'..'Z' } }
    }

    /**
     * The identifier a point starts from. An airport or database point keeps the one the file
     * states, as rewriting it would name another point. Otherwise the label is folded, and a
     * [Kind.USER] point loses SD-VFR's suffix, its own 0 based route position: `LOBEL1` at index
     * 1 is `LOBEL`.
     */
    private fun baseIdent(point: ImportedPoint, index: Int, device: Profile): String {
        if (point.kind == Kind.AIRPORT || point.kind == Kind.DATABASE) {
            point.stated?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val folded = fold(point.label)
        if (point.kind == Kind.USER) {
            val suffix = index.toString()
            // Only after SD-VFR's five character stem, so that a user waypoint called V334 at
            // index 4 keeps its 4.
            if (folded.endsWith(suffix) && folded.length - suffix.length == SDVFR_STEM_LEN) {
                return folded.dropLast(suffix.length)
            }
        }
        return folded
    }

    /** Only a name this importer invented may be rewritten to fit. */
    private fun renameable(point: ImportedPoint) =
        point.kind == Kind.USER || point.kind == Kind.UNTYPED

    /**
     * [point] as [device] can be sent it. A point the file names by an identifier [device] cannot
     * be sent, as [goesByName] says, goes as a name the file invented does when the file gives its
     * position: under [fitted]'s name, its last digits kept, and with the position. Such a name is
     * no navigator's: ForeFlight calls the reporting point November 2 of EDDK `DKNOV2`, a GPS 175's
     * database `DKN2`, and it goes as `DKNO2`, a ForeFlight file's `INT` point through [importFpl]
     * to the same name, and another file's here. The point turns [Kind.UNTYPED], so that
     * [baseIdent] keeps its name whole, and [ImportedPoint.uncoded], so that no end reads it as an
     * aerodrome.
     */
    private fun sendable(point: ImportedPoint, device: Profile): ImportedPoint {
        if (point.at == null || renameable(point)) return point
        // The identifier the file states, else its label, as a `.pln` point with no `<ICAO>` gives
        // its `id` alone, judged as written: folded, `Ab-Cd` would pass for a database's `ABCD`.
        val ident = (point.stated?.takeIf { it.isNotBlank() } ?: point.label.orEmpty())
            .trim().uppercase()
        if (ident.isEmpty() || goesByName(ident, device)) return point
        return point.copy(
            label = fitted(fold(ident), device.waypointNameLen),
            kind = Kind.UNTYPED,
            mayBeDecorated = false,
            uncoded = true,
        )
    }

    /**
     * [name], letters and digits alone, cut to [cap] characters from the end of its stem, so that
     * the digits it ends with stay: `DKNOV2` is `DKNO2` and `DKNOV1` `DKNO1`, where a plain cut
     * would make both `DKNOV`.
     */
    private fun fitted(name: String, cap: Int): String {
        if (name.length <= cap) return name
        val digits = name.takeLastWhile { it in '0'..'9' }
        if (digits.isEmpty() || digits.length >= cap) return name.take(cap)
        return name.dropLast(digits.length).take(cap - digits.length) + digits
    }

    /**
     * Whether [ident] can go to [device] as the name of a point its database holds: no longer than
     * its cap, and of [isIdentChar]'s characters but the hyphen. Navigation databases name their
     * points with letters and digits alone, so a hyphenated name is the file's own on every model,
     * and an import is the same whichever model it is made for.
     */
    private fun goesByName(ident: String, device: Profile): Boolean =
        ident.length <= device.waypointNameLen && ident.all(::isIdentChar) && '-' !in ident

    /** A character a navigator reads in a point's name: a capital letter, a digit or a hyphen. */
    private fun isIdentChar(c: Char) = c in 'A'..'Z' || c in '0'..'9' || c == '-'

    /**
     * Shorten names to [Profile.waypointNameLen], keeping them distinct across the route.
     *
     * The navigator's parser reads that many characters and stops inside a longer name, so the
     * `:F:` handler misses the comma before the position and flags the message malformed. A unique
     * truncation is kept, `LOBELISQUE` to `LOBEL`. Every member of a colliding group takes its 0
     * based route position instead, the one thing every format shares, so four abbeys become
     * `ABBA5`, `ABBA7`, `ABB10` and `ABB11`. Identifiers the file stated count as taken, and so
     * does a name only one place wants, which is that place's: the two places a file calls `D`
     * go around the `D1` a third holds. A point the route passes twice, one name at one position,
     * keeps one name, which a GPS 175 builds once and visits again.
     */
    private fun fitNames(
        points: List<ImportedPoint>,
        bases: List<String>,
        reserved: Set<String>,
        device: Profile,
    ): List<String> {
        // A stated name goes out as itself or not at all, so it is measured as itself.
        val wanted = points.mapIndexed { i, point ->
            if (renameable(point)) bases[i].take(device.waypointNameLen) else bases[i]
        }
        // A point given by its position alone keeps an empty name here: a GTN is sent the bare
        // position, and a GPS 175 a name the encoder makes clear of the names the route sends.
        fun place(i: Int) = wanted[i] to points[i].at?.ident
        val shared = points.indices.filter { wanted[it].isNotEmpty() }.map(::place).distinct()
            .groupingBy { it.first }.eachCount().filterValues { it > 1 }.keys
        val taken = reserved.toMutableSet()
        points.forEachIndexed { i, point -> if (!renameable(point)) taken += wanted[i] }
        val claimed = points.indices
            .filter { renameable(points[it]) && bases[it].isNotEmpty() }
            .map { wanted[it] }
            .filter { it !in shared && it !in taken }
            .toSet()
        val given = mutableMapOf<Pair<String, String?>, String>()

        return points.mapIndexed { i, point ->
            if (!renameable(point) || bases[i].isEmpty()) return@mapIndexed wanted[i]
            given[place(i)]?.let { return@mapIndexed it }
            val base = bases[i]
            val truncated = wanted[i]
            val index = i.toString().takeLast(device.waypointNameLen)
            val candidates = sequence {
                if (truncated !in shared) yield(truncated)
                yield(base.take((device.waypointNameLen - index.length).coerceAtLeast(0)) + index)
                for (n in 1..99) {
                    yield(base.take((device.waypointNameLen - 2).coerceAtLeast(0)) + digits(n, 2))
                }
            }
            val fit = if (truncated in claimed) truncated
            else candidates.firstOrNull { it !in taken && it !in claimed } ?: truncated
            taken += fit
            given[place(i)] = fit
            fit
        }
    }

    /**
     * Fold a run of points at one coordinate into the one that says the most: a `.pln` writes
     * each end twice, as an `Airport` and a `User` point. A circuit that passes a landmark twice
     * with something between keeps both.
     */
    private fun collapse(points: List<ImportedPoint>): List<ImportedPoint> {
        val out = mutableListOf<ImportedPoint>()
        for (point in points) {
            val last = out.lastOrNull()
            // The same coordinate, not merely the same wire position: the duplicate is a file
            // repeating itself, and two places can share a wire position.
            if (last != null && point.at != null && point.at == last.at) {
                val kept = if (rank(point.kind) > rank(last.kind)) point else last
                // An end the route name calls ZZZZ stays one, whichever point says the most.
                out[out.size - 1] = kept.copy(
                    uncoded = last.uncoded || point.uncoded,
                    holdsHere = last.holdsHere || point.holdsHere,
                )
                continue
            }
            out += point
        }
        return out
    }

    private fun rank(kind: Kind) = when (kind) {
        Kind.AIRPORT -> 3
        Kind.DATABASE -> 2
        Kind.USER -> 1
        Kind.UNTYPED -> 0
    }

    /**
     * An aerodrome at each end where the file gives one, and a point where it does not, as for an
     * unlicensed strip. [RouteParser.parse] reads the ends of the route box the same way.
     */
    private fun fromPoints(imported: List<ImportedPoint>, device: Profile): ParsedRoute {
        val points = collapse(imported).map { sendable(it, device) }
        if (points.size < 2) {
            throw RouteParseException(
                "every point in this route is at the same place, so there is nothing to fly",
                Problem.AllPointsSame,
            )
        }
        val bases = points.mapIndexed { i, point -> baseIdent(point, i, device) }
        val departure = airport(points.first(), bases.first(), device)
        val arrival = airport(points.last(), bases.last(), device)
        // Reserved as sent, `LFPL` and not the file's `LFPLL`, so that no en route point is
        // shortened onto one. The file's name for an aerodrome is not sent, so it takes nothing.
        val sent = bases.mapIndexed { i, base ->
            val aerodrome = (i == 0 && departure != null) || (i == bases.lastIndex && arrival != null)
            if (aerodrome) "" else base
        }
        val names = fitNames(points, sent, setOfNotNull(departure, arrival), device)

        val from = if (departure != null) 1 else 0
        val to = if (arrival != null) points.size - 1 else points.size
        val enroute: List<RouteElement> = (from until to).map { i ->
            element(points[i], names[i], device)
        }
        // A hold's fix is named as the route box shows it, once.
        val holds = points.indices.filter { points[it].holdsHere }.map { i ->
            when {
                i == 0 && departure != null -> departure
                i == points.lastIndex && arrival != null -> arrival
                else -> when (val e = enroute[i - from]) {
                    is UserWaypoint -> e.ident
                    is Waypoint -> e.ident
                    is Coordinate -> e.ident
                    else -> names[i]
                }
            }
        }.distinct()
        // The aerodrome's position rides on its `:F:` fix, settling a duplicated identifier.
        return ParsedRoute(
            departure?.let { Departure(it, at = points.first().at) },
            enroute,
            arrival?.let { Arrival(it, at = points.last().at) },
            holdsLeftOut = holds,
        )
    }

    /**
     * The aerodrome identifier for an end, or null when the file gives none: what a point typed
     * `AIRPORT` is called, else, for a point the file types as the pilot's own, SD-VFR's decorated
     * form alone (`LFPLL` to `LFPL`), else, for a point the file leaves untyped, [icaoWord]. An
     * `AIRPORT` identifier over [Profile.airportNameLen] stays a fix, as only `:DA:`/`:AA:` have
     * that cap, and so does a hyphenated one, which no database holds. A database point is an
     * aerodrome only when its identifier is four letters, like SkyDemon's `<sym>EBGB`, since the
     * recovery rules would cut an intersection `MANAK` to `MANA`. An [ImportedPoint.uncoded] end is
     * an aerodrome only when typed `AIRPORT`.
     */
    private fun airport(point: ImportedPoint, base: String, device: Profile): String? {
        if (base.isEmpty()) return null
        if (point.kind == Kind.AIRPORT) {
            return base.takeIf { it.length <= device.airportNameLen && '-' !in it }
        }
        if (point.uncoded) return null
        if (point.kind == Kind.DATABASE) {
            return base.takeIf { it.length == ICAO_AERODROME_LEN && it.all { c -> c in 'A'..'Z' } }
        }
        // A `.pln` `User` point or SkyDemon's `WP - HOME` is the pilot's own, whatever its name.
        if (point.kind == Kind.USER) {
            if (!point.mayBeDecorated) return null
            return DECORATED_AIRPORT.matchEntire(base)?.groupValues?.get(1)
        }
        return icaoWord(point.label)
    }

    /** An ICAO location indicator, which is four letters (Doc 7910). */
    private const val ICAO_AERODROME_LEN = 4

    /** How many characters of a label SD-VFR takes before it appends a sequence number. */
    private const val SDVFR_STEM_LEN = 5

    private fun element(point: ImportedPoint, name: String, device: Profile): RouteElement {
        if (name.isEmpty()) {
            return point.at ?: throw RouteParseException("a route point has neither a name nor a position")
        }
        // No point from a file is an airway, whatever its name looks like: every format here
        // describes places, and a reporting point called E9 has the shape of an airway.
        if (renameable(point) && point.at != null) {
            // A name the file invented, or left untyped, goes with its position, as the navigator
            // may know no such name. One that still does not fit falls back to the bare position.
            return runCatching {
                UserWaypoint(name, point.at.lat, point.at.lon)
                    .also { it.checkName(device.waypointNameLen) }
            }.getOrElse { point.at }
        }
        // A stated name [goesByName] turns away gets here only from a point the file gives no
        // position, which [sendable] leaves as it is, and is refused: hyphenated, it names no
        // database's point, with no position to send instead, and that refusal, which asks for
        // one, comes first, as a position cures the rest too. Too long, or holding a character no
        // identifier holds, it is not ours to shorten.
        if ('-' in name) {
            throw RouteParseException(
                "\"$name\" has a hyphen, which no navigation database puts in a point's name, " +
                    "and the file gives no position to send instead",
                Problem.HyphenWithoutPosition(name),
            )
        }
        if (name.length > device.waypointNameLen) {
            throw RouteParseException(
                "\"$name\" is ${name.length} characters and the navigator reads " +
                    "${device.waypointNameLen}. It came from the file as an identifier, so " +
                    "shortening it would name a different waypoint",
                Problem.StatedIdentTooLong(name, name.length, device.waypointNameLen),
            )
        }
        if (!name.all(::isIdentChar)) {
            throw RouteParseException(
                "\"$name\" is not an identifier the navigator can read",
                Problem.BadIdentifier(name),
            )
        }
        // A database point goes as a [Waypoint] with its position, as Garmin's own client sends
        // one: the navigator picks among duplicated identifiers by position, and a GTN is still
        // sent the name.
        return Waypoint(name, point.at)
    }

    /**
     * Parse, and say so in words when the file is not XML, since a parser's own message means
     * nothing to a pilot. A document type is refused for what it is: none of these formats has
     * one.
     */
    private fun parse(bytes: ByteArray): XmlElement = try {
        parseXml(bytes)
    } catch (e: XmlException) {
        if (e.doctype) {
            throw RouteParseException("this file declares a document type", Problem.UnrecognisedFile)
        }
        e.encoding?.let {
            throw RouteParseException(
                "this file is written in $it, an encoding this does not read. It has to be saved " +
                    "as UTF-8 first",
                Problem.UnreadableEncoding(it),
            )
        }
        throw RouteParseException(
            "this file is not readable as XML. A route has to be the file the planner exported, " +
                "not a screenshot of it or a copy pasted into a document",
            Problem.NotXml,
        )
    }

    /**
     * The elements named [name] by local name, the root among them, whether or not the file
     * bothered to declare a namespace.
     */
    private fun all(root: XmlElement, name: String): List<XmlElement> =
        if (root.localName == name) listOf(root) + root.descendants(name) else root.descendants(name)
}
