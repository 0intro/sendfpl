package app.sendfpl

import kotlin.test.Test
import kotlin.test.assertEquals

class RouteLinkTest {

    /** A link as another app or a web page writes it, and the route both apps read from it. */
    private val cases = listOf(
        "sendfpl://send?route=LFPL%20CLM%20LFQB" to "LFPL CLM LFQB",
        "sendfpl://send?route=LFPL+MLN+LFQB" to "LFPL MLN LFQB",
        "sendfpl:send?route=LFPL%20LFPK" to "LFPL LFPK",
        "sendfpl://send?from=planner&route=LFPL&route=LFPK" to "LFPL",
        "sendfpl://send?route=LFPL%2BCLM" to "LFPL+CLM",
        "sendfpl://send?route=Saint-%C3%89tienne" to "Saint-Étienne",
        "sendfpl://send?route=50%25%20done%" to "50% done%",
        "sendfpl://send?route=%zz%4" to "%zz%4",
        "sendfpl://send?route=LFPL#LFPK" to "LFPL",
        "sendfpl://send?route=" to "",
        "sendfpl://send?route" to null,
        "sendfpl://send?routes=LFPL" to null,
        "sendfpl://send#route=LFPL" to null,
        "sendfpl://send" to null,
    )

    @Test
    fun `both apps read a link's route alike`() {
        for ((link, want) in cases) assertEquals(want, linkRoute(link), link)
    }
}
