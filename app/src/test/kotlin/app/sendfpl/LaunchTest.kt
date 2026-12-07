package app.sendfpl

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which intent the route box reads as the activity starts, and when it reads none. */
class LaunchTest {

    @Test
    fun `a share is read`() {
        assertEquals("share", unread(restored = false, saved = null, launched = "share", flags = 0))
    }

    @Test
    fun `a recreated activity reads what it saved it had yet to`() {
        assertNull(unread(restored = true, saved = null, launched = "share", flags = 0))
    }

    /**
     * A share waiting for a transfer to end is saved with the activity. If the process dies, the
     * system recreates the activity with the intent that first started it, which the box read
     * long ago: the one to read is the share still waiting.
     */
    @Test
    fun `after a process death the share still waiting is read`() {
        assertEquals("second", unread(restored = true, saved = "second", launched = "first", flags = 0))
    }

    /**
     * Back finishes a task that a share started, and Recents starts it again with the same intent
     * and no saved state: read again, an old route would replace what is in the box.
     */
    @Test
    fun `a relaunch from Recents is not read again`() {
        val fromRecents = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
        assertNull(unread(restored = false, saved = null, launched = "share", flags = fromRecents))
    }
}
