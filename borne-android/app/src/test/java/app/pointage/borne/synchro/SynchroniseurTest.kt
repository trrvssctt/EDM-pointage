package app.pointage.borne.synchro

import app.pointage.borne.reseau.ApiTerminal
import app.pointage.borne.reseau.EtatAgent
import app.pointage.borne.reseau.InfosSite
import app.pointage.borne.reseau.ReponseGalerie
import app.pointage.borne.reseau.ResultatSynchro
import app.pointage.borne.reseau.TerminalNonAutorise
import app.pointage.borne.stockage.Pointage
import app.pointage.borne.stockage.StockageMemoire
import app.pointage.borne.stockage.Tentative
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Faux serveur : reproduit l'idempotence par UUID de recevoir_pointages(). */
class FauxServeur : ApiTerminal {
    var joignable = true
    var autorise = true
    val recus = LinkedHashSet<String>()
    val tentatives = LinkedHashSet<String>()
    val annules = LinkedHashSet<String>()
    var refuser: Set<String> = emptySet()
    var nbLots = 0
    var versionGalerie = "v1"
    var appelsGalerie = 0

    private fun verifier() {
        if (!joignable) throw IOException("injoignable")
        if (!autorise) throw TerminalNonAutorise("Terminal non autorisé")
    }

    override fun configuration(): InfosSite { verifier(); return InfosSite("TRM-BKO-03", "Siège · Bamako", 1) }
    override fun galerie(versionConnue: String): ReponseGalerie {
        verifier(); appelsGalerie++
        return ReponseGalerie(versionGalerie, if (versionConnue == versionGalerie) null else JSONArray())
    }
    override fun etatAgent(matricule: String) = EtatAgent(null, null)
    override fun envoyerPointages(lot: List<Pointage>): ResultatSynchro {
        verifier(); nbLots++
        val acceptes = mutableListOf<String>(); val doublons = mutableListOf<String>(); val rejetes = mutableMapOf<String, String>()
        for (p in lot) when {
            p.uuid in recus -> doublons += p.uuid
            p.uuid in refuser -> rejetes[p.uuid] = "matricule inconnu"
            else -> { recus += p.uuid; acceptes += p.uuid }
        }
        return ResultatSynchro(acceptes, doublons, rejetes)
    }
    override fun envoyerTentatives(lot: List<Tentative>): ResultatSynchro {
        verifier(); lot.forEach { tentatives += it.uuid }
        return ResultatSynchro(lot.map { it.uuid }, emptyList(), emptyMap())
    }
    override fun envoyerAnnulations(uuids: List<String>): ResultatSynchro {
        verifier(); annules += uuids
        return ResultatSynchro(uuids, emptyList(), emptyMap())
    }
}

class SynchroniseurTest {
    private val serveur = FauxServeur()
    private val stockage = StockageMemoire()
    private val galeriesRecues = mutableListOf<String>()
    private val cache = object : CacheSynchro {
        override fun sauverGalerie(version: String, agents: JSONArray) { galeriesRecues += version }
        override fun sauverSite(infos: InfosSite) {}
    }
    private val maintenant = 1_797_840_131_000L
    private fun synchro(version: String = "") = Synchroniseur(serveur, stockage, cache, version, null, {}, { maintenant })

    private fun pointage(i: Int) = Pointage("uuid-%05d".format(i), "EDM-001", "2026-12-21T08:00:00+00:00",
        maintenant - 1000 + i, "ENTREE", 0.6f, true)

    @Test
    fun horsLignePuisRetourDuReseauSansDoublon() {
        val s = synchro()
        serveur.joignable = false
        repeat(3) { stockage.ajouterPointage(pointage(it)) }
        assertFalse(s.cycle())
        assertEquals(Reseau.HORS_LIGNE, s.etat.value.reseau)
        assertEquals(3, s.etat.value.nbEnAttente)
        assertTrue(serveur.recus.isEmpty())

        serveur.joignable = true
        assertTrue(s.cycle())
        assertEquals(Reseau.EN_LIGNE, s.etat.value.reseau)
        assertEquals(0, s.etat.value.nbEnAttente)
        assertEquals(3, serveur.recus.size)
        assertEquals("TRM-BKO-03", s.etat.value.infos?.terminal)
    }

    @Test
    fun reponsePerdueLeRenvoiEstUnDoublon() {
        // Le serveur a enregistré le lot mais la réponse n'est jamais arrivée : la borne renvoie le même UUID.
        val p = pointage(1)
        stockage.ajouterPointage(p)
        serveur.recus += p.uuid
        synchro().cycle()
        assertEquals(1, serveur.recus.size)
        assertEquals(1, stockage.pointages.getValue(p.uuid).etat)
    }

    @Test
    fun pointageRefuseConserveEtPlusRenvoye() {
        val p = pointage(1)
        stockage.ajouterPointage(p)
        serveur.refuser = setOf(p.uuid)
        val s = synchro()
        s.cycle(); s.cycle()
        assertEquals(1, serveur.nbLots)
        assertEquals(2, stockage.pointages.getValue(p.uuid).etat)
        assertEquals("matricule inconnu", stockage.pointages.getValue(p.uuid).erreur)
    }

    @Test
    fun grosseFileEnvoyeeParLotsDeDeuxCents() {
        repeat(450) { stockage.ajouterPointage(pointage(it)) }
        synchro().cycle()
        assertEquals(3, serveur.nbLots)
        assertEquals(450, serveur.recus.size)
        assertEquals(0, stockage.nbEnAttente())
    }

    @Test
    fun tentativesEtAnnulationsTransmises() {
        stockage.ajouterTentative(Tentative("t-1", "2026-12-21T08:00:00+00:00", "VISAGE_INCONNU", null, 0.2f, false))
        stockage.ajouterPointage(pointage(1))
        stockage.marquerPointages(listOf(pointage(1).uuid), emptyMap())
        stockage.annuler(pointage(1).uuid)
        synchro().cycle()
        assertEquals(setOf("t-1"), serveur.tentatives)
        assertEquals(setOf(pointage(1).uuid), serveur.annules)
        assertTrue(stockage.annulationsEnAttente(10).isEmpty())
    }

    @Test
    fun galerieTelechargeeSeulementSiElleAChange() {
        val nouvelles = mutableListOf<JSONArray>()
        val s = Synchroniseur(serveur, stockage, cache, "", null, { nouvelles += it }, { maintenant })
        s.cycle(); s.cycle()
        assertEquals(1, nouvelles.size)
        assertEquals(listOf("v1"), galeriesRecues)
        serveur.versionGalerie = "v2"
        s.cycle()
        assertEquals(2, nouvelles.size)
    }

    @Test
    fun terminalRevoque() {
        serveur.autorise = false
        stockage.ajouterPointage(pointage(1))
        val s = synchro()
        assertFalse(s.cycle())
        assertEquals(Reseau.REFUSE, s.etat.value.reseau)
        assertEquals(1, stockage.nbEnAttente())   // rien n'est perdu
    }

    @Test
    fun purgeDesElementsTransmisAnciens() {
        val ancien = pointage(1).copy(uuid = "ancien", instantMs = maintenant - Synchroniseur.CONSERVATION_MS - 1)
        stockage.ajouterPointage(ancien)
        stockage.ajouterPointage(pointage(2))
        synchro().cycle()
        assertFalse("ancien" in stockage.pointages)
        assertTrue(pointage(2).uuid in stockage.pointages)
    }
}
