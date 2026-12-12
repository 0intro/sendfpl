package app.sendfpl.ios

import app.sendfpl.FileTooLargeException
import app.sendfpl.UnopenableFileException
import app.sendfpl.cxp.AuthException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.writeToURL

/** The iPhone app's reading of a credential file, of a route file and of a share. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosStoreTest {

    private val token = "00".repeat(48)

    @Test
    fun `a credential reads as the Android app reads it`() {
        val c = parseCredential("""{"user_id": 7, "token": "$token", "entitlement": "0102"}""")
        assertEquals(7L, c.userId)
        assertContentEquals(ByteArray(48), c.token)
    }

    @Test
    fun `a refusal names what is wrong`() {
        assertEquals("not valid JSON", assertFailsWith<AuthException> { parseCredential("{") }.message)
        val e = assertFailsWith<AuthException> { parseCredential("""{"user_id": 7, "token": "$token"}""") }
        assertEquals("missing \"entitlement\"", e.message)
    }

    private fun file(text: String, name: String = "sendfpl-test-${text.length}.gfp"): NSURL {
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + name)
        NSString.create(string = text).writeToURL(url, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        return url
    }

    @Test
    fun `a file is read whole up to the limit and refused past it`() {
        val text = "FPN/RI:F:LFPL:F:LFPK"
        assertEquals(text, readAtMost(file(text), text.length).decodeToString())
        val e = assertFailsWith<FileTooLargeException> { readAtMost(file(text), text.length - 1) }
        assertTrue(e.limit == text.length - 1)
    }

    /**
     * A share reads its route files alone, best first, whatever the size of a pilot log beside
     * them, and deletes every copy made for the app, whichever were read.
     */
    @Test
    fun `a share reads its route files and deletes every copy`() {
        val share = listOf(
            file("<DivelementsFlightPlanner />", "sendfpl-share.flightplan"),
            file("x".repeat(64), "sendfpl-share Pilot Log.html"),
            file("FPN/RI:F:LFPL:F:LFPK", "sendfpl-share.fpl"),
        )
        val read = takeShare(share, 32)
        assertEquals(listOf("sendfpl-share.fpl", "sendfpl-share.flightplan"), read.map { it.first })
        val left = share.filter { NSFileManager.defaultManager.fileExistsAtPath(it.path!!) }
        assertTrue(left.isEmpty(), "copies left: $left")
        assertFailsWith<UnopenableFileException> { takeShare(share, 32) }
    }

    /** A file Files opens in place is read where it lies and left there. */
    @Test
    fun `a share leaves a file opened in place`() {
        val fm = NSFileManager.defaultManager
        val caches = fm.URLsForDirectory(NSCachesDirectory, NSUserDomainMask).first() as NSURL
        fm.createDirectoryAtURL(
            caches, withIntermediateDirectories = true, attributes = null, error = null,
        )
        val url = caches.URLByAppendingPathComponent("sendfpl-in-place.fpl")!!
        val written = NSString.create(string = "FPN/RI:F:LFPL:F:LFPK")
            .writeToURL(url, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        assertTrue(written, "could not write ${url.path}")
        try {
            val read = takeShare(listOf(url), 32)
            assertEquals(listOf("sendfpl-in-place.fpl"), read.map { it.first })
            assertTrue(fm.fileExistsAtPath(url.path!!), "the file opened in place is gone")
        } finally {
            fm.removeItemAtURL(url, null)
        }
    }

    /** A route file that does not open is passed over for the next. */
    @Test
    fun `a share passes over a file that does not open`() {
        val fpl = file("FPN/RI:F:LFPL:F:LFPK", "sendfpl-gone.fpl")
        val native = file("<DivelementsFlightPlanner />", "sendfpl-gone.flightplan")
        NSFileManager.defaultManager.removeItemAtURL(fpl, null)
        val read = takeShare(listOf(fpl, native), 32)
        assertEquals(listOf("sendfpl-gone.flightplan"), read.map { it.first })
    }
}
