package app.pointage.borne.stockage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class HorodatageTest {
    private val instant = 1_797_840_131_000L // 2026-12-21 08:02:11 UTC
    private val bamako = TimeZone.getTimeZone("Africa/Bamako")
    private val paris = TimeZone.getTimeZone("Europe/Paris")
    private val newYork = TimeZone.getTimeZone("America/New_York")

    @Test
    fun formatIdentiqueAuPython() {
        // datetime.now().astimezone().replace(microsecond=0).isoformat()
        assertEquals("2026-12-21T08:02:11+00:00", Horodatage.local(instant, bamako))
        assertEquals("2026-12-21T09:02:11+01:00", Horodatage.local(instant, paris))
        assertEquals("2026-12-21T03:02:11-05:00", Horodatage.local(instant, newYork))
    }

    @Test
    fun heureServeurSansFuseau() {
        assertEquals(instant, Horodatage.depuisServeur("2026-12-21T09:02:11", paris))
        assertEquals(instant, Horodatage.depuisServeur("2026-12-21T09:02:11.123456", paris))
        assertNull(Horodatage.depuisServeur("n'importe quoi", paris))
    }

    @Test
    fun debutDuJourLocal() {
        assertEquals(1_797_807_600_000L, Horodatage.debutDuJour(instant, paris))
    }
}
