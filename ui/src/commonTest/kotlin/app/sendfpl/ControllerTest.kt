package app.sendfpl

import app.sendfpl.cxp.Carrier
import app.sendfpl.cxp.Credential
import app.sendfpl.cxp.CxpEvent
import app.sendfpl.cxp.DemoNavigator
import app.sendfpl.cxp.FrameStream
import app.sendfpl.cxp.ProductData
import app.sendfpl.cxp.ProductId
import app.sendfpl.cxp.Profiles
import app.sendfpl.cxp.TOKEN_LEN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private val token = ByteArray(TOKEN_LEN) { it.toByte() }
private val demoCredential = Credential(1, token, byteArrayOf(1))
private const val ROUTE = "LFPL LOBEL,N48475E002522 LFPK"

private class MemoryStore(
    var credential: Credential? = demoCredential,
    override var profileProductId: Long = 0,
) : Store {
    var saved: String? = null

    override fun loadCredential() = credential

    override fun saveCredential(json: String) {
        saved = json
    }

    override fun clearCredential() {
        credential = null
    }
}

/** A navigator in memory, as an iPhone reaches one: frames as they are, with no transport. */
private class DemoLine(private val navigator: DemoNavigator) : Line {
    override suspend fun open(onEvent: (CxpEvent) -> Unit): Carrier = FrameStream(navigator, onEvent)

    override fun close() = navigator.close()
}

/**
 * A navigator in memory whose line holds its first close until [release], as a socket can take its
 * time to close once the plan is up.
 */
private class SlowClosingLine(private val navigator: DemoNavigator) : Line {
    private val released = CompletableDeferred<Unit>()
    private var closes = 0

    fun release() {
        released.complete(Unit)
    }

    override suspend fun open(onEvent: (CxpEvent) -> Unit): Carrier = FrameStream(navigator, onEvent)

    override fun close() {
        if (closes++ == 0) runBlocking { released.await() }
        navigator.close()
    }
}

/**
 * A line that never opens, until it is closed. Its open ignores the coroutine's cancellation, as a
 * socket's connect does, so only [close] ends it.
 */
private class StuckLine : Line {
    private val closed = CompletableDeferred<Unit>()

    override suspend fun open(onEvent: (CxpEvent) -> Unit): Carrier {
        withContext(NonCancellable) { closed.await() }
        throw IllegalStateException("closed while opening")
    }

    override fun close() {
        closed.complete(Unit)
    }
}

/** The apps' shared half, on real threads, since a transfer blocks there as it does on a phone. */
class ControllerTest {

    private fun controller(store: Store = MemoryStore()) =
        Controller(CoroutineScope(Dispatchers.Default + SupervisorJob()), Dispatchers.Default, store)
            .apply { credentialPresent(true) }

    /** The state once [done] holds, waited for on real time. */
    private suspend fun Controller.await(done: (RouteState) -> Boolean): RouteState =
        withContext(Dispatchers.Default) { withTimeout(20_000) { state.first(done) } }

    private suspend fun Controller.sent(line: Line): RouteState {
        send(line, "demo")
        return await { !it.busy && it.outcome != null }
    }

    @Test
    fun `a typed route is previewed for the model in use`() {
        val c = controller()
        c.setRoute(ROUTE)
        assertEquals("FPN/RI:F:LFPL:F:LOBEL,N48475E002522:F:LFPK", c.state.value.preview)
        assertTrue(c.state.value.canSend)
    }

    @Test
    fun `a route goes up and the navigator is described`() = runTest {
        val navigator = DemoNavigator(token)
        val c = controller()
        c.setRoute(ROUTE)
        val end = c.sent(DemoLine(navigator))
        assertEquals(Outcome.Success, end.outcome)
        assertEquals(Step.DONE, end.step)
        assertEquals(listOf("FPN/RI:F:LFPL:F:LOBEL,N48475E002522:F:LFPK"), navigator.uploads)
        assertEquals("connecting to demo", end.log.first())
        assertEquals("GPS 175", end.info.productData?.name)
        assertFalse(end.usedPickerModel)
    }

    /** A GTN is sent a user waypoint as its position alone, and the model is kept for next time. */
    @Test
    fun `a navigator naming another model is sent that model's route`() = runTest {
        val store = MemoryStore()
        val navigator = DemoNavigator(token, productId = Profiles.GTN.productId)
        val c = controller(store)
        c.setRoute(ROUTE)
        val end = c.sent(DemoLine(navigator))
        assertEquals(listOf("FPN/RI:F:LFPL:F:N48475E002522:F:LFPK"), navigator.uploads)
        assertEquals(Profiles.GTN, end.device)
        assertEquals(navigator.uploads.single(), end.preview, "the preview follows the model")
        assertEquals(Profiles.GTN.productId, store.profileProductId)
    }

    /** A Cancel once the plan is up leaves the send the success it was, and recorded as one. */
    @Test
    fun `a cancel after the plan is delivered is ignored`() = runTest {
        val line = SlowClosingLine(DemoNavigator(token))
        val c = controller()
        c.setRoute(ROUTE)
        var recorded = false
        c.send(line, "demo", onSent = { recorded = true })
        c.await { it.step == Step.DONE }
        c.cancelSend()
        line.release()
        val end = c.await { !it.busy }
        assertEquals(Outcome.Success, end.outcome)
        assertTrue(recorded)
    }

    @Test
    fun `a credential the navigator does not hold stops at authentication`() = runTest {
        val navigator = DemoNavigator(ByteArray(TOKEN_LEN))
        val c = controller()
        c.setRoute(ROUTE)
        val failure = assertIs<Outcome.Failure>(c.sent(DemoLine(navigator)).outcome)
        assertEquals(Step.AUTHENTICATING, failure.step)
        assertTrue(navigator.uploads.isEmpty())
    }

    @Test
    fun `a refused upload is a failure`() = runTest {
        val navigator = DemoNavigator(token, refuse = true)
        val c = controller()
        c.setRoute(ROUTE)
        assertIs<Outcome.Failure>(c.sent(DemoLine(navigator)).outcome)
        assertTrue(navigator.uploads.isEmpty())
    }

    @Test
    fun `no credential fails before the line opens`() = runTest {
        val line = StuckLine()
        val c = controller(MemoryStore(credential = null))
        c.setRoute(ROUTE)
        val failure = assertIs<Outcome.Failure>(c.sent(line).outcome)
        assertEquals(Step.CONNECTING, failure.step)
        assertEquals(listOf("failed: no credential imported"), c.state.value.log)
    }

    /** Cancel closes a line still opening, and leaves no outcome to report. */
    @Test
    fun `a cancelled send ends quietly`() = runTest {
        val c = controller()
        c.setRoute(ROUTE)
        c.send(StuckLine(), "demo")
        c.await { it.log.isNotEmpty() }
        c.cancelSend()
        val end = c.await { !it.busy }
        assertNull(end.outcome)
        assertEquals("cancelled", end.log.last())
    }

    /** The log names the files a share brings, and the platform's log their extensions alone. */
    @Test
    fun `the log names the files a share brings`() = runTest {
        val traced = mutableListOf<String>()
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val c = Controller(scope, Dispatchers.Default, MemoryStore()) { traced += it }
        c.opened(listOf("Lognes - Troyes.flightplan", "Lognes - Troyes.FPL", "Pilot Log", null))
        assertEquals(
            listOf("opened 4 files: Lognes - Troyes.flightplan, Lognes - Troyes.FPL, Pilot Log, ?"),
            c.state.value.log,
        )
        assertEquals(listOf("opened 4 files: .flightplan .fpl ? ?"), traced)
        c.opened(listOf("route.gfp"))
        assertEquals("opened 1 file: route.gfp", c.state.value.log.last())
        c.opened(emptyList())
        assertEquals("opened 0 files", c.state.value.log.last())
        assertEquals("opened 0 files", traced.last())
        c.opened(listOf("Nice to St. Tropez", "Plan v1.2 final", "route.gfp"))
        assertEquals("opened 3 files: ? ? .gfp", traced.last())
        c.opened(listOf("St.Tropez", "LFPL.LFPK", "Pilot Log.html", "Lognes.GPX"))
        assertEquals("opened 4 files: ? ? ? .gpx", traced.last())
    }

    /** A link puts its route in the box, and a bare link keeps the box as it was. */
    @Test
    fun `a link puts its route in the box`() = runTest {
        val c = controller()
        c.acceptLink("sendfpl://send?route=LFPL+CLM%20LFQB")
        assertEquals("LFPL CLM LFQB", c.state.value.routeText)
        c.acceptLink("sendfpl://send")
        assertEquals("LFPL CLM LFQB", c.state.value.routeText)
    }

    @Test
    fun `an imported file shows its identifiers and its preview`() = runTest {
        val c = controller()
        c.importFile { "route.gfp" to "FPN/RI:F:LFPL:F:PMN:F:LFPK".encodeToByteArray() }
        val end = c.await { !it.importing && it.parsed != null }
        assertEquals("LFPL PMN LFPK", end.routeText)
        assertEquals("FPN/RI:F:LFPL:F:PMN:F:LFPK", end.preview)
    }

    /**
     * A route saved and restored, as a platform does for a process the system ends, gives back the
     * box and what goes on the wire, with the positions the file gave its bare names.
     */
    @Test
    fun `a saved route comes back with its file's positions`() = runTest {
        val first = controller()
        val gfp = "FPN/RI:F:LFPL,N48493E002374:F:MLN,N48273E002488:F:LFPK"
        first.importFile { "route.gfp" to gfp.encodeToByteArray() }
        val imported = first.await { !it.importing && it.parsed != null }
        assertEquals("LFPL MLN LFPK", imported.routeText)
        assertEquals(gfp, imported.preview)
        val saved = first.savedRoute()
        val second = controller()
        second.restoreRoute(SavedRoute(saved.text, saved.placed))
        assertEquals(imported.routeText, second.state.value.routeText)
        assertEquals(imported.preview, second.state.value.preview)
    }

    /** A change of model imports again all the files a share gave, which its route can need. */
    @Test
    fun `a share is imported again whole for another model`() = runTest {
        val c = controller()
        val broken = "<flight-plan><route></route></flight-plan>".encodeToByteArray()
        val gfp = "FPN/RI:F:LFPL:F:PMN:F:LFPK".encodeToByteArray()
        c.importFiles { listOf("p.fpl" to broken, "p.gfp" to gfp) }
        assertEquals("LFPL PMN LFPK", c.await { !it.importing && it.parsed != null }.routeText)
        c.selectProfile("gtn")
        val again = c.await { !it.importing && it.device == Profiles.GTN }
        assertEquals("LFPL PMN LFPK", again.routeText)
        assertNull(again.routeError)
    }

    /**
     * A route from SkyDemon's own `.flightplan` keeps its mark across a change of model, which
     * imports the file again, and loses it on an edit, which makes the box the pilot's route.
     */
    @Test
    fun `a route from SkyDemon's flightplan is marked until edited`() = runTest {
        val c = controller()
        val native = "<DivelementsFlightPlanner><PrimaryRoute Start=\"N484930.00 E0023740.00\">" +
            "<RhumbLineRoute To=\"N485012.00 E0030054.00\" /></PrimaryRoute></DivelementsFlightPlanner>"
        c.importFile { "p.flightplan" to native.encodeToByteArray() }
        val imported = c.await { !it.importing && it.parsed != null }
        assertEquals(true, imported.parsed?.fromSkyDemonFlightplan)
        c.selectProfile("gtn")
        val again = c.await { !it.importing && it.device == Profiles.GTN }
        assertEquals(true, again.parsed?.fromSkyDemonFlightplan)
        c.setRoute(again.routeText + " ")
        assertEquals(false, c.state.value.parsed?.fromSkyDemonFlightplan)
    }

    /**
     * A hold ForeFlight draws as a racetrack is left out of the route and named, across a change
     * of model, which imports the file again, until an edit makes the box the pilot's route.
     */
    @Test
    fun `a ForeFlight hold left out is named until edited`() = runTest {
        val c = controller()
        val points = listOf(
            listOf("LFPL", "AIRPORT", "48.821944", "2.622778"),
            listOf("CLM", "VOR", "48.844639", "3.013861"),
            listOf("Hold-Loc-0", "", "48.84407582911325", "3.021671870682781"),
            listOf("Hold-Loc-1", "", "48.84158785645909", "3.02856056317296"),
            listOf("CLM", "VOR", "48.844639", "3.013861"),
            listOf("LFQB", "AIRPORT", "48.321667", "4.016667"),
        )
        val file = "<flight-plan><flight-data></flight-data><waypoint-table>" +
            points.joinToString("") { (id, type, lat, lon) ->
                "<waypoint><identifier>$id</identifier><type>$type</type>" +
                    "<lat>$lat</lat><lon>$lon</lon></waypoint>"
            } +
            "</waypoint-table><route>" +
            points.joinToString("") { (id, type) ->
                "<route-point><waypoint-identifier>$id</waypoint-identifier>" +
                    "<waypoint-type>$type</waypoint-type></route-point>"
            } +
            "</route></flight-plan>"
        c.importFile { "ForeFlight.fpl" to file.encodeToByteArray() }
        val imported = c.await { !it.importing && it.parsed != null }
        assertEquals("LFPL CLM LFQB", imported.routeText)
        assertEquals(listOf("CLM"), imported.parsed?.holdsLeftOut)
        c.selectProfile("gtn")
        val again = c.await { !it.importing && it.device == Profiles.GTN }
        assertEquals(listOf("CLM"), again.parsed?.holdsLeftOut)
        c.setRoute(again.routeText + " ")
        assertEquals(emptyList(), c.state.value.parsed?.holdsLeftOut)
    }

    /**
     * Send is off from the moment a file is asked for, and so through a choice among several
     * files shared at once, which is made while reading.
     */
    @Test
    fun `Send is off while a file is read`() = runTest {
        val c = controller()
        c.setRoute(ROUTE)
        val release = CompletableDeferred<Unit>()
        c.importFile {
            runBlocking { release.await() }
            "route.gfp" to "FPN/RI:F:LFPL:F:PMN:F:LFPK".encodeToByteArray()
        }
        assertFalse(c.state.value.canSend)
        release.complete(Unit)
        assertTrue(c.await { !it.importing && it.routeText == "LFPL PMN LFPK" }.canSend)
    }

    /** A read may wait for the rest of a share still arriving, and Send stays off meanwhile. */
    @Test
    fun `Send is off while a share is still arriving`() = runTest {
        val c = controller()
        c.setRoute(ROUTE)
        val share = CompletableDeferred<List<Pair<String?, ByteArray>>>()
        c.importFiles { share.await() }
        assertFalse(c.state.value.canSend)
        share.complete(listOf("route.gfp" to "FPN/RI:F:LFPL:F:PMN:F:LFPK".encodeToByteArray()))
        assertTrue(c.await { !it.importing && it.routeText == "LFPL PMN LFPK" }.canSend)
    }

    /** A file that cannot be read is worded under the box, and the route in the box stays. */
    @Test
    fun `a file that cannot be read is worded under the box`() = runTest {
        val c = controller()
        c.setRoute(ROUTE)
        c.importFile { throw FileTooLargeException(ROUTE_FILE_LIMIT) }
        val end = c.await { !it.importing && it.routeError != null }
        assertEquals(ROUTE, end.routeText)
        assertNotNull(end.parsed)
    }

    /** The picker re-renders the route in hand, and remembers its model. */
    @Test
    fun `choosing a model renders the route for it`() = runTest {
        val store = MemoryStore()
        val c = controller(store)
        c.setRoute(ROUTE)
        c.selectProfile("gtn")
        assertEquals("FPN/RI:F:LFPL:F:N48475E002522:F:LFPK", c.state.value.preview)
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (store.profileProductId != Profiles.GTN.productId) delay(10) }
        }
    }

    @Test
    fun `a stored credential is present until forgotten`() = runTest {
        val store = MemoryStore()
        val c = controller(store).apply { credentialPresent(false) }
        c.importCredential { "{}" }
        c.await { it.credentialPresent == true }
        assertEquals("{}", store.saved)
        c.forgetCredential()
        assertEquals(false, c.state.value.credentialPresent)
    }

    /** Silence and an unmeasured model are sent the picker's limits alike, and both say so. */
    @Test
    fun `a send under the picker's model says so`() {
        fun named(id: Long) =
            RouteState(outcome = Outcome.Success, info = DeviceInfo(productData = ProductData(id, "", "")))
        assertTrue(RouteState(outcome = Outcome.Success).usedPickerModel)
        assertTrue(named(ProductId.GI_275).usedPickerModel)
        assertFalse(named(ProductId.G2N).usedPickerModel)
        assertFalse(named(ProductId.GTN_6XX_7XX).usedPickerModel)
        assertFalse(RouteState().usedPickerModel)
        assertNotNull(Profiles.byProductId[ProductId.G2N])
    }
}
