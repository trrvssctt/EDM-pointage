package app.pointage.borne

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pointage.borne.stockage.BaseLocale
import app.pointage.borne.stockage.Pointage
import app.pointage.borne.stockage.StockageRoom
import app.pointage.borne.stockage.Tentative
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Requêtes SQL réelles de la file locale (Room), mêmes règles que terminal/stockage_local.py. */
@RunWith(AndroidJUnit4::class)
class StockageRoomTest {
    private val base = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
        BaseLocale::class.java).build()
    private val stockage = StockageRoom(base) { 1_000_000L }

    private fun p(uuid: String, matricule: String = "EDM-001", instant: Long = 500_000L, type: String = "ENTREE") =
        Pointage(uuid, matricule, "2026-12-21T08:00:00+00:00", instant, type, 0.6f, true)

    @After fun fermer() = base.close()

    @Test
    fun fileEtMarquage() {
        stockage.ajouterPointage(p("b", instant = 2)); stockage.ajouterPointage(p("a", instant = 1))
        stockage.ajouterPointage(p("a", instant = 1)) // même UUID : ignoré
        assertEquals(listOf("a", "b"), stockage.pointagesEnAttente(10).map { it.uuid })
        stockage.marquerPointages(listOf("a"), mapOf("b" to "matricule inconnu"))
        assertEquals(0, stockage.nbEnAttente())
        stockage.marquerPointages(listOf("b"), emptyMap()) // un refus n'est pas écrasé par un « transmis »
        assertTrue(stockage.pointagesEnAttente(10).isEmpty())
    }

    @Test
    fun annulations() {
        stockage.ajouterPointage(p("envoye")); stockage.ajouterPointage(p("local"))
        stockage.marquerPointages(listOf("envoye"), emptyMap())
        stockage.annuler("envoye"); stockage.annuler("local")
        assertEquals(listOf("envoye"), stockage.annulationsEnAttente(10))
        assertEquals(0, stockage.nbEnAttente())
        assertNull(stockage.dernierPointageDepuis("EDM-001", 0))
        stockage.marquerAnnulations(listOf("envoye"))
        assertTrue(stockage.annulationsEnAttente(10).isEmpty())
    }

    @Test
    fun dernierPointageDuJour() {
        stockage.ajouterPointage(p("hier", instant = 100, type = "ENTREE"))
        stockage.ajouterPointage(p("matin", instant = 600_000, type = "ENTREE"))
        stockage.ajouterPointage(p("midi", instant = 700_000, type = "SORTIE"))
        stockage.ajouterPointage(p("autre", matricule = "EDM-002", instant = 800_000))
        assertEquals("midi", stockage.dernierPointageDepuis("EDM-001", 500_000)?.uuid)
        assertNull(stockage.dernierPointageDepuis("EDM-001", 900_000))
    }

    @Test
    fun tentativesEtPurge() {
        stockage.ajouterTentative(Tentative("t", "2026-12-21T08:00:00+00:00", "VISAGE_INCONNU", null, 0.1f, false))
        assertEquals("VISAGE_INCONNU", stockage.tentativesEnAttente(10).single().motif)
        stockage.marquerTentatives(listOf("t"))
        stockage.ajouterPointage(p("vieux", instant = 10)); stockage.marquerPointages(listOf("vieux"), emptyMap())
        stockage.ajouterPointage(p("attente", instant = 10))
        stockage.purger(2_000_000)
        assertTrue(stockage.tentativesEnAttente(10).isEmpty())
        assertNull(stockage.dernierPointageDepuis("EDM-001", 0).takeIf { it?.uuid == "vieux" })
        assertEquals(1, stockage.nbEnAttente()) // jamais purgé tant qu'il n'est pas transmis
    }
}
