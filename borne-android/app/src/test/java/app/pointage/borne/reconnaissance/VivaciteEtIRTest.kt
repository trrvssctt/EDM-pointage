package app.pointage.borne.reconnaissance

import app.pointage.borne.reseau.ParametresJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Portage des cas de tests/test_terminal.py (vivacité), plus le contrôle infrarouge et les réglages distants. */
class VivaciteEtIRTest {
    private fun visage(lacet: Float) = Visage(FloatArray(15).also {
        it[2] = 120f; it[3] = 150f; it[14] = 0.95f
        it[4] = 40f; it[6] = 80f; it[8] = 40f + 40f * lacet
    })
    private val sansRetour = ParametresVivacite(retourFace = false)
    private fun rotation(dir: String, p: ParametresVivacite = sansRetour, miroir: Boolean = false) =
        DefiRotation(visage(0.5f), 0, p, miroir, dir)
    private fun DefiRotation.suivre(vararg lacets: Float) = lacets.map { mettreAJour(visage(it)) { 2 } }.last()

    @Test
    fun rotationReussieDansLesDeuxSens() {
        assertTrue(rotation(DROITE).suivre(0.45f, 0.35f, 0.33f, 0.32f))
        assertTrue(rotation(GAUCHE).suivre(0.55f, 0.65f, 0.67f, 0.68f))
    }

    @Test
    fun cameraMiroirInverseLeSens() {
        assertTrue(rotation(DROITE, miroir = true).suivre(0.65f, 0.67f, 0.68f))
        assertFalse(rotation(DROITE, miroir = true).suivre(0.35f, 0.33f, 0.32f))
    }

    @Test
    fun photoPlateNeReussitJamais() {
        val d = rotation(DROITE)
        repeat(100) { assertFalse(d.mettreAJour(visage(0.5f + (it % 3 - 1) * 0.01f)) { 2 }) }
        assertTrue(d.amplitude < ParametresVivacite().amplitudePhoto)
        assertTrue(d.expire(10_001))
    }

    @Test
    fun poseNonTenueNeSuffitPas() {
        assertFalse(rotation(DROITE).suivre(0.33f, 0.5f, 0.33f, 0.5f, 0.33f))
    }

    @Test
    fun mauvaisSensSignalePuisCorrige() {
        val d = rotation(DROITE)
        d.suivre(0.68f)
        assertTrue(d.sensInverse)
        // Partir du mauvais côté compte : la progression se mesure depuis la position la plus opposée.
        assertTrue(d.suivre(0.5f, 0.5f, 0.5f))
        assertFalse(d.sensInverse)
    }

    @Test
    fun retourFaceExigeAvantDeValider() {
        val d = rotation(DROITE, ParametresVivacite())
        assertFalse(d.suivre(0.35f, 0.33f, 0.32f))
        assertTrue(d.tourne)
        assertEquals("Revenez face à la caméra", d.consigne)
        assertFalse(d.suivre(0.30f, 0.35f))
        assertTrue(d.suivre(0.45f))
    }

    @Test
    fun amplitudeDistinguePhotoEtPersonne() {
        val personne = rotation(DROITE).apply { suivre(0.5f, 0.6f, 0.4f, 0.55f, 0.45f) }
        assertTrue(personne.amplitude > 0.06f)
    }

    @Test
    fun clignement() {
        val d = DefiClignement(visage(0.5f), 0)
        val sequence = listOf(2, 2, 0, 0, 0, 2)
        val resultats = sequence.map { n -> d.mettreAJour(visage(0.5f)) { n } }
        assertEquals(listOf(false, false, false, false, false, true), resultats)
    }

    @Test
    fun clignementTropBrefOuTropLongRefuse() {
        val bref = DefiClignement(visage(0.5f), 0)
        assertFalse(listOf(2, 2, 0, 2).map { n -> bref.mettreAJour(visage(0.5f)) { n } }.last())
        val long = DefiClignement(visage(0.5f), 0)
        assertFalse((listOf(2, 2) + List(12) { 0 } + 2).map { n -> long.mettreAJour(visage(0.5f)) { n } }.last())
    }

    @Test
    fun choixDuDefi() {
        val p = ParametresVivacite(defis = setOf(DefiClignement.TYPE))
        assertTrue(choisirDefi(visage(0.5f), { 2 }, 0, p) is DefiClignement)
        // Yeux non détectables (lunettes, reflets) : rotation à la place.
        assertTrue(choisirDefi(visage(0.5f), { 0 }, 0, p) is DefiRotation)
        val directions = (0 until 40).map {
            (choisirDefi(visage(0.5f), { 2 }, 0, sansRetour.copy(defis = setOf("tourner")), aleatoire = Random(it)) as DefiRotation).direction
        }.toSet()
        assertEquals(setOf(DROITE, GAUCHE), directions)
    }

    // --- Infrarouge ---

    private val b = Boite(0.4f, 0.3f, 0.2f, 0.3f)

    @Test
    fun recouvrement() {
        assertEquals(1f, b.recouvrement(b), 1e-6f)
        assertEquals(0f, b.recouvrement(Boite(0.7f, 0.7f, 0.1f, 0.1f)), 1e-6f)
        assertEquals(1f / 3, b.recouvrement(b.copy(x = 0.5f)), 1e-5f)
    }

    @Test
    fun verdicts() {
        val p = ParametresIR()
        assertEquals(VerdictIR.INDISPONIBLE, ControleIR.evaluer(b, null, p))
        assertEquals(VerdictIR.SANS_VISAGE, ControleIR.evaluer(b, MesureIR(emptyList(), 40f), p))
        assertEquals(VerdictIR.DECALE, ControleIR.evaluer(b, MesureIR(listOf(b.copy(x = 0.1f)), 40f), p))
        assertEquals(VerdictIR.PLAT, ControleIR.evaluer(b, MesureIR(listOf(b), 4f), p))
        assertEquals(VerdictIR.CONFORME, ControleIR.evaluer(b, MesureIR(listOf(b), 40f), p))
        // Décalage calibré : la boîte IR attendue est déplacée.
        val decale = b.copy(x = b.x + 0.1f)
        assertEquals(VerdictIR.CONFORME, ControleIR.evaluer(b, MesureIR(listOf(decale), 40f), p.copy(decalageX = 0.1f)))
    }

    @Test
    fun calibrationRetrouveLeDecalage() {
        val vrai = ParametresIR(decalageX = 0.05f, decalageY = -0.03f, echelle = 0.9f)
        val paires = (0 until 7).map { i ->
            val r = Boite(0.2f + i * 0.05f, 0.25f + i * 0.02f, 0.2f + i * 0.01f, 0.3f)
            r to ControleIR.recaler(r, vrai)
        } + (Boite(0.3f, 0.3f, 0.2f, 0.3f) to Boite(0.9f, 0.9f, 0.05f, 0.05f)) // détection aberrante
        assertTrue(ControleIR.proches(vrai, ControleIR.calibrer(paires)))
    }

    @Test
    fun suiviIR() {
        val p = ParametresIR()
        assertNull(SuiviIR(p).apply { repeat(5) { ajouter(VerdictIR.INDISPONIBLE) } }.refus())
        assertEquals(VerdictIR.INDISPONIBLE, SuiviIR(p.copy(obligatoire = true)).apply { ajouter(VerdictIR.INDISPONIBLE) }.refus())
        assertNull(SuiviIR(p).apply { repeat(3) { ajouter(VerdictIR.CONFORME) }; ajouter(VerdictIR.PLAT) }.refus())
        assertEquals(VerdictIR.PLAT, SuiviIR(p).apply { repeat(2) { ajouter(VerdictIR.CONFORME) }; repeat(3) { ajouter(VerdictIR.PLAT) } }.refus())
        assertNull(SuiviIR(p.copy(actif = false)).apply { ajouter(VerdictIR.SANS_VISAGE) }.refus())
    }

    // --- Réglages distants ---

    @Test
    fun reglagesAbsentsDonnentLesValeursParDefaut() {
        assertEquals(ParametresAntiFraude(), ParametresJson.lire(null))
        assertEquals(ParametresAntiFraude(), ParametresJson.lire(JSONObject("{}")))
    }

    @Test
    fun reglagesLusEtBornes() {
        val p = ParametresJson.lire(JSONObject("""
            {"vivacite": {"ecart_requis": 5, "duree_max_s": 8, "defis": ["cligner", "inconnu"]},
             "ir": {"obligatoire": true, "decalage_x": 0.02, "contraste_min": 15}}
        """))
        assertEquals(0.4f, p.vivacite.ecartRequis)       // valeur absurde ramenée dans les bornes
        assertEquals(8_000L, p.vivacite.dureeMaxMs)
        assertEquals(setOf("cligner"), p.vivacite.defis)
        assertTrue(p.ir.obligatoire)
        assertEquals(0.02f, p.ir.decalageX, 1e-6f)
        assertEquals(15f, p.ir.contrasteMin)
        assertEquals(ParametresIR().recouvrementMin, p.ir.recouvrementMin)
    }
}
