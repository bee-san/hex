package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStylesTest {
    @Test fun chatAppsAreCasualAndWorkAppsPolished() {
        assertEquals(Style.Casual, AppStyles.styleFor(Style.Polished, "com.whatsapp", on = true))
        assertEquals(Style.Polished, AppStyles.styleFor(Style.Casual, "com.linkedin.android", on = true))
        assertEquals(Style.Polished, AppStyles.styleFor(Style.Polished, "com.linkedin.android", on = true))
    }
    @Test fun offKeepsTheChosenStyle() {
        assertEquals(Style.Polished, AppStyles.styleFor(Style.Polished, "com.whatsapp", on = false))
        assertEquals(Style.Casual, AppStyles.styleFor(Style.Casual, "com.linkedin.android", on = false))
    }
    @Test fun anUnlistedOrUnknownAppKeepsTheChosenStyle() {
        assertEquals(Style.Casual, AppStyles.styleFor(Style.Casual, "com.example.notes", on = true))
        assertEquals(Style.Polished, AppStyles.styleFor(Style.Polished, null, on = true))
    }
    @Test fun notesAndVerbatimAreKeptEverywhere() {
        for (chosen in listOf(Style.Notes, Style.Verbatim)) {
            assertEquals(chosen, AppStyles.styleFor(chosen, "com.whatsapp", on = true))
            assertEquals(chosen, AppStyles.styleFor(chosen, "com.linkedin.android", on = true))
        }
    }
    @Test fun noAppIsOnBothLists() {
        assertTrue((AppStyles.casual intersect AppStyles.polished).isEmpty())
    }
}
