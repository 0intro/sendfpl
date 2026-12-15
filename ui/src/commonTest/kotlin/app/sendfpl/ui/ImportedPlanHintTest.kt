package app.sendfpl.ui

import app.sendfpl.cxp.Profiles
import app.sendfpl.ui.resources.*
import kotlin.test.Test
import kotlin.test.assertEquals

/** The hint after an upload names what each model's panel shows: see [importedPlanHint]. */
class ImportedPlanHintTest {

    @Test
    fun `each model gets the hint of its own panel`() {
        assertEquals(Res.string.outcome_sent_detail, importedPlanHint(Profiles.GPS175))
        assertEquals(Res.string.outcome_sent_detail_gtn, importedPlanHint(Profiles.GTN))
        assertEquals(Res.string.outcome_sent_detail_gtn, importedPlanHint(Profiles.GTN_XI))
        assertEquals(Res.string.outcome_sent_detail_nxi, importedPlanHint(Profiles.NXI))
    }
}
