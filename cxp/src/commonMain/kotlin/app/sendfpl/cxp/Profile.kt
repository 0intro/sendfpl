package app.sendfpl.cxp

/**
 * One navigator's ARINC 702A parser limits: the receiving rules, which are stricter than Garmin's
 * encoder. Each cap is read out of that device's own parser, at the addresses given on its entry
 * in [Profiles], and never inferred from another model. `ProfileTest` pins the table against a
 * copy transcribed by hand.
 */
data class Profile(
    /**
     * The model as Garmin's product table spells it, or its pilot's guide when the table has none
     * or names it by a bare suffix: the table's "NXi" is the G1000 NXi.
     */
    val name: String,
    /** The Connext product id the device reports, or 0 when it has not been resolved. */
    val productId: Long,
    /** The identifier cap the `:F:` handler passes to the parser's token reader. */
    val waypointNameLen: Int,
    /** The cap the `:DA:`/`:AA:` handler passes: an ICAO identifier. */
    val airportNameLen: Int,
    /** The cap the `.` handler passes, for the airway chained in `:F:SAC.V334.LIN`. */
    val airwayNameLen: Int = 0,
    /** The first cap the `:D:`/`:A:`/`:AP:` handler passes, for the procedure name. */
    val procedureNameLen: Int = 0,
    /** That handler's second cap, for the transition after the dot in `KEPEC3.BTY`. */
    val transitionNameLen: Int = 0,
    /** The parser's own length check, applied before it looks at any element. A hard reject. */
    val maxRouteLen: Int,
    /**
     * How many waypoints the navigator holds in one flight plan, from the model's pilot's guide or,
     * for the G1000 NXi, its parser's count, or 0 when it has not been read. It bounds the plan
     * rather than a name, far below [maxRouteLen]: a hundred `:F:XXXXX` are 800 of its 3520 bytes.
     * The points this encoder emits are a lower bound on what the navigator ends up with, since it
     * expands procedures and airways out of its own database.
     */
    val maxWaypoints: Int = 0,
    /**
     * Sends a [UserWaypoint] as its position alone, `:F:N48475E002522`, instead of
     * `:F:LOBEL,N48475E002522`.
     *
     * A property of the flight plan builder, not a parser cap: every model parses both forms. A
     * GPS 175 keeps a name its database cannot place as a waypoint of the plan alone, which its
     * panel labels FMS RTE WPT (`FUN_e6541f9c` in the device build, the trainer's `FUN_10005f30`).
     * A GTN keeps it only when the import activates the plan (`FUN_10005dd0` in the 6.72.9
     * trainer, `FUN_10010bd0` in the GTN Xi), which takes `FPN/RP`, and a Connext upload is
     * `FPN/RI`, so it locks the name. Sent a bare position, every model reuses a user waypoint it
     * holds within 0.01 degree, with its name (the GPS 175's `FUN_e6523664`, the GTN's
     * `FUN_100089d0`), or makes one named `USRnnn`, as the GTN's pilot's guide says (section 4.5).
     * A database point keeps its name on every model: see [Waypoint].
     */
    val bareUserWaypoints: Boolean = false,
    /**
     * Reads a hyphen in a `:F:` element as the start of a second place and bearing,
     * `PMN090-MLN180`, rather than as part of a name. The GTN Xi's parser does (`FUN_10004580`),
     * and takes a point named `BTG-A` as BTG wherever its position says. The G1000 NXi's splits it
     * too (`FUN_100c3000`), and its builder locks the name. The GPS 175's and the GTN's read the
     * hyphen into the name. No navigation database holds a hyphenated identifier, so such a name
     * is refused rather than sent, and a file's point named so goes as its position where the
     * file gives one.
     */
    val hyphenSplitsPoint: Boolean = false,
    /**
     * Writes a hyphenated approach as navigation databases store it, five characters at most: the
     * hyphen dropped, and a space in its place after a runway of two digits, so R05-Y goes as
     * `R05 Y`, I33R-Y as `I33RY` and VOR-A as `VORA`. A name without a hyphen goes as it is. The
     * G1000 NXi's parser reads an approach to its `.`, a hyphen or a space kept (`FUN_100c2b90`),
     * and its builder finds the approach only by the stored name: the trainer removed R05-Y, R05Y
     * and R05-Y.GJ401 with "Unknown procedure removed from imported flight plan." and loaded
     * `R05 Y`, `I33RY`, `VORA` and `I05`. The GPS 175 and the GTNs take Garmin's R05-Y.
     */
    val storedApproachName: Boolean = false,
    /**
     * Sends a [Coordinate] under a name of this encoder's making with its position,
     * `:F:WPT1,N48475E002522`, instead of the bare position. A GPS 175 makes a permanent user
     * waypoint of a bare position, or takes a user waypoint it holds within 0.01 degree and draws
     * the point there (`FUN_e6523664`), while it keeps a named point outside its database in the
     * flight plan alone, an FMS RTE WPT, at the position sent (`FUN_e6541f9c`). See [buildRoute]
     * for the names.
     */
    val namesPositions: Boolean = false,
    /**
     * The least distance in metres the navigator lets a point it inserts by its database id, a
     * database point or a user waypoint, lie from the point before it, or 0 for a navigator that
     * takes one at any distance. A GPS 175 refuses the whole import below 25 m (`FUN_e654a3e0`,
     * measuring with `FUN_e651dfc4`), and [foldClosePoints] leaves out what it would refuse.
     * Unlike a cap, a 0 here is measured: the GTNs took a user waypoint 0.5 m after an aerodrome.
     */
    val minPointSpacing: Int = 0,
) {
    /**
     * Whether the waypoint, airport and route length caps are known. Any other cap left at zero has
     * not been read for this device, and [buildRoute] does not enforce it. `ProfileTest` requires
     * every cap of a published profile.
     */
    val isValid: Boolean get() = waypointNameLen > 0 && airportNameLen > 0 && maxRouteLen > 0
}

/**
 * Thrown when a route is built for a navigator with no measured profile. Another model's caps will
 * not do, because a name over a cap is not truncated: `FUN_e654bf2c` copies at most the cap and
 * leaves the read pointer inside the name, the point is committed under the shorter name with any
 * position after it unread, and the main loop flags the whole message malformed.
 */
class UnknownDeviceException(message: String) : Exception(message)

object Profiles {
    /**
     * GPS 175, GNC 355 and GNX 375: one product id, one firmware family. Read from the device
     * build's `SYS_DBM.exe` at 3.30 and, agreeing, the PC trainer's `DBM.dll` at 3.21.2 (token
     * reader `0x10006b00`, waypoint `0x100069c0`, airport `0x10006bb8`, airway `0x10006c66`,
     * procedure `0x10007076`, transition `0x100070c0`, length check `0x100031c2`).
     * [Profile.maxWaypoints] is from its pilot's guide: 99 flight plans of at most 100 waypoints.
     * [Profile.minPointSpacing] is `FUN_e654a3e0`'s, and both trainers refused a point under it.
     */
    val GPS175 = Profile(
        name = "GNX 375/GPS 175/GNC 355",
        productId = PRODUCT_ID_G2N,
        waypointNameLen = 5,
        airportNameLen = 4,
        airwayNameLen = 5,
        procedureNameLen = 10,
        transitionNameLen = 5,
        maxRouteLen = 0xdc0,
        maxWaypoints = 100,
        namesPositions = true,
        minPointSpacing = 25,
    )

    /**
     * GTN 6xx/7xx, from the 6.72.9 trainer's `DBM_MAIN.dll`, whose parser lives in `udb_rte.c`
     * rather than the GPS 175's `udb_rte_prj.c`. Token reader `0x10007080`, waypoint `0x10006f2a`,
     * airport `0x1000714b`, airway `0x1000723a`, procedure `0x100076ab`, transition `0x100076f5`.
     *
     * Its caps equal [GPS175]'s, recovered independently rather than copied. The parsers agree on
     * everything an encoder can emit, not beyond: the `:H:` holding pattern handler reads a 5
     * character fix name on the GPS 175 and a 13 character one here.
     *
     * [Profile.maxWaypoints] is the import limit in the GTN 725/750 Pilot's Guide, 190-01007-03
     * Rev. R, section 4.5, and an upload is an import.
     */
    val GTN = Profile(
        name = "GTN 6xx/7xx",
        productId = PRODUCT_ID_GTN,
        waypointNameLen = 5,
        airportNameLen = 4,
        airwayNameLen = 5,
        procedureNameLen = 10,
        transitionNameLen = 5,
        maxRouteLen = 0xdc0,
        maxWaypoints = 99,
        bareUserWaypoints = true,
    )

    /**
     * The GTN Xi series, from the 21.3.7 trainer's `dbm_sim.dll`, whose parser is Garmin's DLS one
     * (`FUN_100059c0`, `DLS_arinc_parse_fpl_uplink` in Garmin's own apps) rather than either of the
     * above. A handler tests a name's length after reading it: a waypoint by `cmp $0x5` at
     * `0x10004893` and `0x1000494e`, the rest with `FUN_10074f30`, a search for its NUL within the
     * cap plus one: airport `0x10002874`, airway `0x100044ef`, procedure `0x100037f0`, transition
     * `0x10003809`. Its length check is `0x1000d83d`.
     *
     * Its product id is read, not seen on the wire: the trainer's system software is 006-B3188-XX,
     * and a Flight Stream 510 reports the number in its navigator's part number as that
     * navigator's id (`CXA_prod_info_set_cnnctd_lru`), as 006-B1026 is the GTN's 1026.
     * [Profile.maxWaypoints] is the import limit in the GTN Xi Pilot's Guide, 190-02327-03 Rev. G.
     */
    val GTN_XI = Profile(
        name = "GTN Xi",
        productId = PRODUCT_ID_GTN_XI,
        waypointNameLen = 5,
        airportNameLen = 4,
        airwayNameLen = 5,
        procedureNameLen = 10,
        transitionNameLen = 5,
        maxRouteLen = 0xdc0,
        maxWaypoints = 99,
        bareUserWaypoints = true,
        hyphenSplitsPoint = true,
    )

    /**
     * The G1000 NXi, from the Cirrus SR2X trainer 20.81's `iop_d_sim.dll`, whose Connext module
     * parses an upload itself (`FUN_1000a1d0`) with Garmin's DLS parser, in a version of seven tags
     * (`FUN_100c2150`). A waypoint is tested against 6 after reading (`FUN_100c3000`), an airport
     * by a NUL search within 5 (`FUN_100c2b10`), an airway against 5 (`FUN_100c2e40`), a procedure
     * under 11 and its transition by a NUL search within 6 (`FUN_100c2b90`), and the route against
     * 0xdc1 before the parser and in it. The `:F:` handler splits a point at a hyphen, as the GTN
     * Xi's does, and the trainer locked `BTG-A`, with its position or without, where the GTN Xi
     * takes BTG.
     *
     * Its product id is read, not seen on the wire: the unit software is 006-B1177-66, and a Flight
     * Stream 510 reports the number in its navigator's part number as that navigator's id. Garmin
     * Pilot's table names 1177 "NXi". [Profile.maxWaypoints] is the parser's own count, which goes
     * no further than 99: the trainer stored a plan of 99 points and dropped plans of 100 and 101
     * whole, with no message, once their transfer was acknowledged. Its builder takes a named point
     * from its database only within 0.01 degree of the position sent, in latitude and in longitude
     * (`FUN_10036950`, `FUN_100378d0`), and locks it otherwise, as a GTN does. A position alone
     * becomes a user waypoint, one it holds within 0.01 degree or a new one named USRnnn
     * (`FUN_10036b20`), so a user waypoint is sent as its position. Its point spacing is measured:
     * the trainer took a user waypoint 0.48 m after an aerodrome, as the GTNs do. The insert,
     * `FUN_100375a0`, drops only a point that is the one before it, so a position given twice, or
     * again within 0.01 degree, is one point. Its approach names are measured too: the trainer
     * loaded an approach sent as its database stores it, and removed every other spelling.
     */
    val NXI = Profile(
        name = "G1000 NXi",
        productId = PRODUCT_ID_NXI,
        waypointNameLen = 5,
        airportNameLen = 4,
        airwayNameLen = 5,
        procedureNameLen = 10,
        transitionNameLen = 5,
        maxRouteLen = 0xdc0,
        maxWaypoints = 99,
        bareUserWaypoints = true,
        hyphenSplitsPoint = true,
        storedApproachName = true,
    )

    /** Keyed by Connext product id. Deliberately short: a device is here only once read. */
    val byProductId: Map<Long, Profile> = mapOf(
        GPS175.productId to GPS175,
        GTN.productId to GTN,
        GTN_XI.productId to GTN_XI,
        NXI.productId to NXI,
    )

    /**
     * Every name that selects a profile, aliases included. [mapOf] keeps insertion order, so a
     * picker built from it is stable.
     */
    private val byName: Map<String, Profile> = mapOf(
        "gps175" to GPS175,
        "gnc355" to GPS175,
        "gnx375" to GPS175,
        "gtn" to GTN,
        "gtnxi" to GTN_XI,
        "nxi" to NXI,
    )

    /** One name per profile, for a picker: three of the names select the same entry. */
    val selectable: List<Pair<String, Profile>>
        get() = byName.entries.distinctBy { it.value.productId }.map { it.key to it.value }

    /** An unrecognised id is an error, never a default. */
    fun forProductId(id: Long): Profile =
        byProductId[id] ?: throw UnknownDeviceException("no flight plan profile for product id $id")

    fun named(name: String): Profile =
        byName[name] ?: throw UnknownDeviceException("no flight plan profile named \"$name\"")

    /**
     * The widest waypoint cap across [byProductId]: a sanity bound where no device is in hand, not
     * the real limit, which is the selected profile's cap.
     */
    val maxAnyWaypointNameLen: Int get() = byProductId.values.maxOf { it.waypointNameLen }
}

// Restated rather than read from [ProductId], which comes from Garmin Pilot's product list:
// ProfileTest asserts the two sources agree, and unifying them would delete that check.
private const val PRODUCT_ID_G2N = 2800L
private const val PRODUCT_ID_GTN = 1026L
private const val PRODUCT_ID_GTN_XI = 3188L
private const val PRODUCT_ID_NXI = 1177L
