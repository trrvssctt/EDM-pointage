package app.pointage.borne.reconnaissance

import app.pointage.borne.noyau.NoyauBorne
import app.pointage.borne.stockage.StockageMemoire
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

class GalerieEtAutomateTest {
    private fun unitaire(indice: Int) = FloatArray(Parametres.DIMENSION).also { it[indice] = 1f }

    /** Encodage identique à vecteur_vers_b64 (numpy float32 petit-boutiste). */
    private fun b64(v: FloatArray): String {
        val tampon = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { tampon.putFloat(it) }
        return Base64.getEncoder().encodeToString(tampon.array())
    }

    private fun galerie() = Galerie.depuisJson(JSONArray().apply {
        put(JSONObject(mapOf("matricule" to "EDM-001", "nom" to "Traoré", "prenom" to "Awa",
            "site_rattachement_id" to 1, "site_rattachement" to "Siège", "tous_sites" to false,
            "sites_autorises" to JSONArray(listOf(3)), "gabarits" to JSONArray(listOf(b64(unitaire(0)), b64(unitaire(1)))))))
        put(JSONObject(mapOf("matricule" to "EDM-002", "nom" to "Diallo", "prenom" to "Moussa",
            "site_rattachement_id" to 2, "site_rattachement" to "Sikasso", "tous_sites" to true,
            "sites_autorises" to JSONArray(), "gabarits" to JSONArray(listOf(b64(unitaire(2)))))))
    })

    @Test
    fun decodeLesSignaturesDuServeur() {
        val v = FloatArray(Parametres.DIMENSION) { it / 1000f }
        assertTrue(v.contentEquals(Galerie.base64VersVecteur(b64(v))))
    }

    @Test
    fun identifieLeMeilleurCandidatAuDessusDuSeuil() {
        val g = galerie()
        assertEquals(2, g.taille)
        assertEquals("EDM-001", g.identifier(unitaire(1)).matricule)
        assertEquals("EDM-002", g.identifier(unitaire(2)).matricule)
        val inconnu = g.identifier(unitaire(5))
        assertNull(inconnu.matricule)
        assertEquals(0f, inconnu.score)
    }

    @Test
    fun regleDAutorisationMultisite() {
        val awa = galerie().agents.getValue("EDM-001")
        assertTrue(awa.autoriseSur(1))   // site de rattachement
        assertTrue(awa.autoriseSur(3))   // site autorisé
        assertFalse(awa.autoriseSur(2))
        assertTrue(awa.autoriseSur(null)) // site inconnu (borne pas encore synchronisée)
        assertTrue(galerie().agents.getValue("EDM-002").autoriseSur(9))
        assertEquals("AT", awa.initiales)
    }

    private val stockage = StockageMemoire()
    private var horloge = 0L
    private val noyau = NoyauBorne(stockage, { 2 }, { true }, { null }, {},
        maintenantMs = { 1_797_840_131_000L + horloge }, monotoneMs = { horloge })
    /** Défi imposé : rotation vers la droite, caméra non inversée (le tirage au sort est testé à part). */
    private val automate = Automate(noyau, { horloge },
        nouveauDefi = { v, _, t, p -> DefiRotation(v, t, p, cameraMiroir = false, direction = DROITE) })

    /** Visage de 120 px ; lacet = position du nez entre les yeux (0,5 de face, diminue en tournant à droite). */
    private fun visage(lacet: Float = 0.5f) = Visage(FloatArray(15).also {
        it[2] = 120f; it[3] = 150f; it[14] = 0.95f
        it[4] = 40f; it[6] = 80f; it[8] = 40f + 40f * lacet
    })

    private class FausseImage(var sig: FloatArray, var ir: VerdictIR = VerdictIR.INDISPONIBLE) : MesuresImage {
        override fun signature() = sig
        override fun yeuxOuverts() = 2
        override fun verdictIR() = ir
    }

    private val sansCalcul = object : MesuresImage {
        override fun signature(): FloatArray = error("trop tôt")
        override fun yeuxOuverts(): Int = error("trop tôt")
        override fun verdictIR(): VerdictIR = error("trop tôt")
    }

    private fun pas(v: Visage?, img: MesuresImage, g: Galerie = galerie()): EtatBorne {
        val e = automate.traiter(v, 30, g, img)
        horloge += 100
        return e
    }

    /** Présente le visage pendant 8 images (100 ms d'écart) ; la 8e déclenche l'identification. */
    private fun presenter(img: MesuresImage, g: Galerie = galerie()): EtatBorne {
        repeat(Parametres.IMAGES_STABLES - 1) { assertTrue(pas(visage(), sansCalcul, g) is EtatBorne.Analyse) }
        return pas(visage(), img, g)
    }

    /** Tourne la tête à droite pendant 3 images, puis revient face à la caméra. */
    private fun tourner(img: MesuresImage): EtatBorne {
        repeat(3) { assertTrue(pas(visage(0.3f), img) is EtatBorne.Defi) }
        return pas(visage(0.45f), img)
    }

    private fun pointer(sig: FloatArray): EtatBorne {
        val img = FausseImage(sig)
        val e = presenter(img)
        return if (e is EtatBorne.Defi) tourner(img) else e
    }

    @Test
    fun agentReconnuDefiReussiEtPointageEnregistre() {
        val img = FausseImage(unitaire(2))
        val defi = presenter(img) as EtatBorne.Defi            // EDM-002, autorisé partout
        assertEquals("Tournez lentement la tête vers la droite", defi.consigne)
        assertEquals(0, stockage.nbEnAttente())                // rien d'enregistré avant le défi
        repeat(3) { pas(visage(0.3f), img) }
        assertEquals("Revenez face à la caméra", (automate.etat as EtatBorne.Defi).consigne)
        val r = pas(visage(0.45f), img) as EtatBorne.Succes
        assertEquals("EDM-002", r.agent.matricule)
        assertEquals("ENTREE", r.pointage.type)
        assertEquals(1, stockage.nbEnAttente())

        // Le résultat reste affiché 5 s, puis retour à l'attente.
        horloge += 4_000
        assertTrue(automate.traiter(null, 30, galerie(), sansCalcul) is EtatBorne.Succes)
        horloge += 1_000
        assertEquals(EtatBorne.Attente, automate.traiter(null, 30, galerie(), sansCalcul))

        // Il revient tout de suite : anti-rebond, sans nouveau défi.
        assertEquals(CodeInfo.DEJA, (presenter(FausseImage(unitaire(2))) as EtatBorne.Info).code)
        assertEquals(1, stockage.nbEnAttente())
    }

    @Test
    fun siteNonAutorise() {
        val r = pointer(unitaire(0)) as EtatBorne.Info          // EDM-001 sur le site 2
        assertEquals(CodeInfo.NON_AUTORISE, r.code)
        assertEquals(0, stockage.nbEnAttente())
        assertEquals("SITE_NON_AUTORISE", stockage.tentatives.values.single().first.motif)
    }

    @Test
    fun visageInconnuJournaliseAuPlusToutesLesDixSecondes() {
        assertEquals(CodeInfo.INCONNU, (pointer(unitaire(5)) as EtatBorne.Info).code)
        horloge += 4_000
        automate.traiter(null, 30, galerie(), sansCalcul)
        assertEquals(CodeInfo.INCONNU, (pointer(unitaire(5)) as EtatBorne.Info).code)
        assertEquals(1, stockage.tentatives.size)
        horloge += 10_000
        automate.traiter(null, 30, galerie(), sansCalcul)
        pointer(unitaire(5))
        assertEquals(2, stockage.tentatives.size)
    }

    @Test
    fun ceNestPasMoi() {
        pointer(unitaire(2))
        assertTrue(automate.annuler())
        assertEquals(CodeInfo.CONTESTE, (automate.etat as EtatBorne.Info).code)
        assertEquals(0, stockage.nbEnAttente())
        assertFalse(automate.annuler())                       // plus rien à annuler
    }

    @Test
    fun choixManuelValableTrenteSecondes() {
        automate.choisirMode("SORTIE")
        assertEquals("SORTIE", automate.modeChoisi())
        assertEquals("SORTIE", (pointer(unitaire(2)) as EtatBorne.Succes).pointage.type)
        assertEquals(null, automate.modeChoisi())             // consommé par le pointage
        automate.choisirMode("SORTIE")
        horloge += 30_001
        assertEquals(null, automate.modeChoisi())
    }

    @Test
    fun visageTropPetitOuIncertainRemetAZero() {
        val petit = Visage(FloatArray(15).also { it[2] = 60f; it[14] = 0.95f })
        val incertain = Visage(FloatArray(15).also { it[2] = 120f; it[14] = 0.6f })
        assertEquals(EtatBorne.Attente, automate.traiter(petit, 0, galerie(), sansCalcul))
        assertEquals(EtatBorne.Attente, automate.traiter(incertain, 0, galerie(), sansCalcul))
    }

    @Test
    fun galerieVide() {
        assertEquals(CodeInfo.GALERIE_VIDE, (presenter(FausseImage(unitaire(0)), Galerie.VIDE) as EtatBorne.Info).code)
    }

    // --- Anti-fraude ---

    /** Visage immobile jusqu'à l'expiration du défi. */
    private fun attendreExpiration(img: MesuresImage, v: (Int) -> Visage): EtatBorne {
        var e: EtatBorne = automate.etat
        var i = 0
        while (e is EtatBorne.Defi) e = pas(v(i++), img)
        return e
    }

    @Test
    fun photoRigidePendantLeDefiSignaleeCommeFraude() {
        val img = FausseImage(unitaire(2))
        presenter(img)
        val r = attendreExpiration(img) { visage(0.5f) } as EtatBorne.Refus
        assertEquals(CodeFraude.PHOTO_OU_ECRAN, r.code)
        assertEquals(0, stockage.nbEnAttente())
        val (t, _) = stockage.tentatives.values.single()
        assertEquals("ECHEC_VIVACITE", t.motif)
        assertEquals("EDM-002", t.matriculeSuppose)
        // L'écran de refus reste affiché 20 s.
        horloge += 19_000
        assertTrue(automate.traiter(null, 30, galerie(), sansCalcul) is EtatBorne.Refus)
        horloge += 1_000
        assertEquals(EtatBorne.Attente, automate.traiter(null, 30, galerie(), sansCalcul))
    }

    @Test
    fun vraiePersonneQuiNeSuitPasLaConsigneNestPasUneFraude() {
        val img = FausseImage(unitaire(2))
        presenter(img)
        // Elle bouge (vers la gauche, du mauvais côté) sans réussir le défi.
        val e = attendreExpiration(img) { visage(if (it % 2 == 0) 0.5f else 0.7f) } as EtatBorne.Info
        assertEquals(CodeInfo.VIVACITE_NON_PROUVEE, e.code)
        assertTrue(stockage.tentatives.isEmpty())
        assertEquals(0, stockage.nbEnAttente())
    }

    @Test
    fun mauvaisSensSignaleALEcran() {
        val img = FausseImage(unitaire(2))
        presenter(img)
        assertTrue((pas(visage(0.7f), img) as EtatBorne.Defi).sensInverse)
        assertFalse((pas(visage(0.5f), img) as EtatBorne.Defi).sensInverse)
    }

    @Test
    fun changementDeVisagePendantLeDefi() {
        val img = FausseImage(unitaire(2))
        presenter(img)
        img.sig = unitaire(7)                                  // une autre personne termine le défi
        val r = tourner(img) as EtatBorne.Refus
        assertEquals(CodeFraude.CHANGEMENT_VISAGE, r.code)
        assertEquals("CHANGEMENT_VISAGE", stockage.tentatives.values.single().first.motif)
        assertEquals(0, stockage.nbEnAttente())
    }

    @Test
    fun aucunVisageEnInfrarougeSignaleCommeFraude() {
        val img = FausseImage(unitaire(2), VerdictIR.SANS_VISAGE) // écran de téléphone : rien en IR
        presenter(img)
        val r = tourner(img) as EtatBorne.Refus
        assertEquals(CodeFraude.INFRAROUGE, r.code)
        assertEquals("ECHEC_VIVACITE", stockage.tentatives.values.single().first.motif)
        assertEquals(0, stockage.nbEnAttente())
    }

    @Test
    fun infrarougeConformeAccepte() {
        val img = FausseImage(unitaire(2), VerdictIR.CONFORME)
        presenter(img)
        assertTrue(tourner(img) is EtatBorne.Succes)
    }

    @Test
    fun personnePartiePendantLeDefiSansSignalement() {
        val img = FausseImage(unitaire(2))
        presenter(img)
        repeat(Automate.ABSENCES_MAX) { assertTrue(pas(null, img) is EtatBorne.Defi) }
        assertEquals(EtatBorne.Attente, pas(null, img))
        assertTrue(stockage.tentatives.isEmpty())
    }
}
