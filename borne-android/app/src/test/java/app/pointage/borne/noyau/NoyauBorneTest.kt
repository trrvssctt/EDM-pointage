package app.pointage.borne.noyau

import app.pointage.borne.reconnaissance.Agent
import app.pointage.borne.reseau.EtatAgent
import app.pointage.borne.stockage.ENTREE
import app.pointage.borne.stockage.Horodatage
import app.pointage.borne.stockage.SORTIE
import app.pointage.borne.stockage.StockageMemoire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoyauBorneTest {
    private val awa = Agent("EDM-001", "Traoré", "Awa", "Siège", 1, tousSites = false, sitesAutorises = setOf(3))
    private val stockage = StockageMemoire()
    private var murale = 1_797_840_131_000L   // 2026-12-21, heure murale
    private var monotone = 0L
    private var enLigne = false
    private var distant: EtatAgent? = null
    private var ajouts = 0

    private fun noyau(site: Int? = 1) = NoyauBorne(stockage, { site }, { enLigne }, { distant }, { ajouts++ },
        maintenantMs = { murale }, monotoneMs = { monotone })

    @Test
    fun premierPointageDuJourEstUneEntreePuisAlternance() {
        val n = noyau()
        val r1 = n.enregistrer(awa, 0.61234f, null) as ResultatPointage.Enregistre
        assertEquals(ENTREE, r1.pointage.type)
        assertTrue(r1.pointage.horsLigne)
        assertEquals(0.6123f, r1.pointage.score)
        assertEquals(1, stockage.nbEnAttente())
        assertEquals(1, ajouts)

        monotone += 61_000; murale += 61_000
        val r2 = n.enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre
        assertEquals(SORTIE, r2.pointage.type)
        assertFalse(r1.pointage.uuid == r2.pointage.uuid)
    }

    @Test
    fun antiRebondDeSoixanteSecondes() {
        val n = noyau()
        n.enregistrer(awa, 0.6f, null)
        monotone += 59_000
        assertTrue(n.dejaPointe("EDM-001"))
        assertEquals(ResultatPointage.DejaPointe, n.enregistrer(awa, 0.6f, null))
        monotone += 2_000
        assertFalse(n.dejaPointe("EDM-001"))
        assertEquals(1, stockage.nbEnAttente())
    }

    @Test
    fun siteNonAutoriseProduitUneTentative() {
        assertEquals(ResultatPointage.SiteNonAutorise, noyau(site = 2).enregistrer(awa, 0.6f, null))
        assertEquals(0, stockage.nbEnAttente())
        assertEquals("SITE_NON_AUTORISE", stockage.tentatives.values.single().first.motif)
    }

    @Test
    fun horsRattachementSurUnSiteAutorise() {
        val r = noyau(site = 3).enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre
        assertTrue(r.horsRattachement)
    }

    @Test
    fun typeForceParLAgent() {
        val r = noyau().enregistrer(awa, 0.6f, SORTIE) as ResultatPointage.Enregistre
        assertEquals(SORTIE, r.pointage.type)
    }

    @Test
    fun lePointageDuServeurSurUnAutreSiteCompte() {
        // Entrée faite ce matin sur un autre site, connue seulement du serveur : la borne propose une sortie.
        enLigne = true
        distant = EtatAgent(ENTREE, "2026-12-21T07:30:00")
        val r = noyau().enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre
        assertEquals(SORTIE, r.pointage.type)
        assertFalse(r.pointage.horsLigne)
    }

    @Test
    fun lesPointagesDHierNeComptentPas() {
        val n = noyau()
        n.enregistrer(awa, 0.6f, null)            // ENTRÉE hier
        murale += 24 * 3600_000L; monotone += 24 * 3600_000L
        assertEquals(ENTREE, (n.enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre).pointage.type)
    }

    @Test
    fun annulationAvantEnvoiRetireDeLaFile() {
        val n = noyau()
        val p = (n.enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre).pointage
        n.annuler(p)
        assertEquals(0, stockage.nbEnAttente())
        assertTrue(stockage.annulations.isEmpty())          // jamais transmis : rien à annuler côté serveur
        assertFalse(n.dejaPointe("EDM-001"))                // l'agent peut repointer aussitôt
        assertEquals("IDENTITE_CONTESTEE", stockage.tentatives.values.single().first.motif)
        assertEquals(ENTREE, n.typeSuivant("EDM-001"))       // le pointage annulé ne compte plus
    }

    @Test
    fun annulationApresEnvoiProgrammeUneAnnulationServeur() {
        val n = noyau()
        val p = (n.enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre).pointage
        stockage.marquerPointages(listOf(p.uuid), emptyMap())
        n.annuler(p)
        assertEquals(listOf(p.uuid), stockage.annulationsEnAttente(10))
    }

    @Test
    fun horodatageAuFormatDeLApi() {
        val p = (noyau().enregistrer(awa, 0.6f, null) as ResultatPointage.Enregistre).pointage
        assertEquals(Horodatage.local(murale), p.horodatage)
    }
}
