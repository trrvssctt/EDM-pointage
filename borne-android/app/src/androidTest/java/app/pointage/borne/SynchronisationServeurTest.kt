package app.pointage.borne

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pointage.borne.config.ConfigurationBorne
import app.pointage.borne.reconnaissance.Galerie
import app.pointage.borne.reseau.ClientApi
import app.pointage.borne.reseau.InfosSite
import app.pointage.borne.stockage.BaseLocale
import app.pointage.borne.stockage.Horodatage
import app.pointage.borne.stockage.Pointage
import app.pointage.borne.stockage.StockageRoom
import app.pointage.borne.stockage.Tentative
import app.pointage.borne.synchro.CacheSynchro
import app.pointage.borne.synchro.Reseau
import app.pointage.borne.synchro.Synchroniseur
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Bout en bout avec un vrai serveur (API inchangée) : hors ligne, retour du réseau, renvoi sans doublon.
 * Ignoré sans serveur. Lancement :
 *   ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.url=http://10.0.2.2:8000 \
 *       -Pandroid.testInstrumentationRunnerArguments.cle=edmt_...
 */
@RunWith(AndroidJUnit4::class)
class SynchronisationServeurTest {
    private val args = InstrumentationRegistry.getArguments()
    private val contexte = InstrumentationRegistry.getInstrumentation().targetContext
    private val cache = object : CacheSynchro {
        override fun sauverGalerie(version: String, agents: JSONArray) {}
        override fun sauverSite(infos: InfosSite) {}
    }

    @Test
    fun horsLignePuisSynchronisationIdempotente() {
        val url = args.getString("url"); val cle = args.getString("cle")
        assumeTrue("Pas de serveur de test indiqué", url != null && cle != null)

        val base = Room.inMemoryDatabaseBuilder(contexte, BaseLocale::class.java).build()
        val stockage = StockageRoom(base)
        val vraiServeur = ClientApi(ConfigurationBorne(url!!, cle!!), stockage::nbEnAttente)

        // Un agent réellement autorisé sur le site de ce terminal.
        val site = vraiServeur.configuration().siteId
        val galerie = Galerie.depuisJson(vraiServeur.galerie("").agents!!)
        val agent = galerie.agents.values.first { it.autoriseSur(site) }

        // 1. Réseau coupé : le pointage reste dans la file.
        val coupe = Synchroniseur(ClientApi(ConfigurationBorne("http://10.0.2.2:1", cle), stockage::nbEnAttente),
            stockage, cache, "", null, {})
        val maintenant = System.currentTimeMillis()
        val p = Pointage(UUID.randomUUID().toString(), agent.matricule, Horodatage.local(maintenant), maintenant,
            "ENTREE", 0.61f, true)
        stockage.ajouterPointage(p)
        stockage.ajouterTentative(Tentative(UUID.randomUUID().toString(), Horodatage.local(maintenant),
            "VISAGE_INCONNU", null, 0.12f, true))
        assertFalse(coupe.cycle())
        assertEquals(Reseau.HORS_LIGNE, coupe.etat.value.reseau)
        assertEquals(1, stockage.nbEnAttente())

        // 2. Retour du réseau : transmis.
        val enLigne = Synchroniseur(vraiServeur, stockage, cache, "", null, {})
        assertTrue(enLigne.cycle())
        assertEquals(0, stockage.nbEnAttente())
        assertTrue(stockage.tentativesEnAttente(10).isEmpty())

        // 3. Même événement renvoyé (réponse perdue, autre file) : le serveur répond « doublon ».
        val r = vraiServeur.envoyerPointages(listOf(p))
        assertEquals(listOf(p.uuid), r.doublons)
        assertTrue(r.acceptes.isEmpty())

        // 4. « Ce n'est pas moi » après transmission : annulation acceptée par le serveur.
        stockage.annuler(p.uuid)
        assertTrue(enLigne.cycle())
        assertTrue(stockage.annulationsEnAttente(10).isEmpty())
        base.close()
    }
}
