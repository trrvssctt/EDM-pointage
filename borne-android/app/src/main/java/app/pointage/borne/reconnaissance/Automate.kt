package app.pointage.borne.reconnaissance

import app.pointage.borne.noyau.Registre
import app.pointage.borne.noyau.ResultatPointage
import app.pointage.borne.stockage.Pointage

/** Durées mesurées sur l'appareil, affichées pour vérifier le critère « moins de 2 secondes ». */
data class Mesures(val detectionMs: Long, val reconnaissanceMs: Long, val depuisPresentationMs: Long)

enum class CodeInfo { INCONNU, DEJA, NON_AUTORISE, GALERIE_VIDE, CONTESTE, VIVACITE_NON_PROUVEE }

/** Raison d'un refus pour fraude (écran rouge, tentative transmise au responsable). */
enum class CodeFraude(val motif: String) {
    PHOTO_OU_ECRAN("ECHEC_VIVACITE"),     // visage rigide pendant le défi
    INFRAROUGE("ECHEC_VIVACITE"),         // pas de visage cohérent en IR : écran ou photo
    CHANGEMENT_VISAGE("CHANGEMENT_VISAGE"), // la personne a changé pendant le défi
}

/** Réglages anti-fraude, modifiables à distance (voir ParametresAntiFraude.depuisJson). */
data class ParametresAntiFraude(
    val vivacite: ParametresVivacite = ParametresVivacite(),
    val ir: ParametresIR = ParametresIR(),
)

sealed interface EtatBorne {
    data object Attente : EtatBorne
    data class Analyse(val progression: Float) : EtatBorne
    data class Defi(
        val type: String,
        val direction: String?,
        val consigne: String,
        val sensInverse: Boolean,
        /** Part du temps restant (1 → 0), pour la barre de progression. */
        val restant: Float,
    ) : EtatBorne
    data class Succes(
        val agent: Agent,
        val pointage: Pointage,
        val horsRattachement: Boolean,
        val mesures: Mesures,
    ) : EtatBorne
    data class Info(val code: CodeInfo, val agent: Agent? = null, val mesures: Mesures? = null, val score: Float? = null) :
        EtatBorne
    data class Refus(val code: CodeFraude) : EtatBorne
}

/** Calculs coûteux sur l'image courante, faits seulement quand l'automate en a besoin. */
interface MesuresImage {
    fun signature(): FloatArray
    fun yeuxOuverts(): Int
    /** Verdict du contrôle infrarouge pour le visage principal (INDISPONIBLE sans flux IR). */
    fun verdictIR(): VerdictIR
}

/**
 * Automate de pointage, d'après terminal/service.py : ATTENTE → ANALYSE → DÉFI → SUCCÈS, INFO ou REFUS.
 * Règle de fraude reprise du poste web (server/app/routers/reconnaissance.py) : seul un visage resté rigide
 * pendant tout le défi est signalé ; une vraie personne qui n'a pas suivi la consigne peut simplement réessayer.
 * Kotlin pur, sans OpenCV ni Android, pour être testé sur la JVM. Thread-safe : la caméra appelle
 * [traiter], l'écran appelle [choisirMode] et [annuler].
 */
class Automate(
    private val registre: Registre,
    private val horlogeMs: () -> Long,
    private val parametres: () -> ParametresAntiFraude = { ParametresAntiFraude() },
    private val nouveauDefi: (Visage, () -> Int, Long, ParametresVivacite) -> Defi =
        { v, yeux, t, p -> choisirDefi(v, yeux, t, p) },
) {
    var etat: EtatBorne = EtatBorne.Attente
        @Synchronized get
        private set
    private var stables = 0
    private var debutPresence = 0L
    private var finEtat = 0L
    private var dernierInconnu = Long.MIN_VALUE / 2
    private var mode: String? = null
    private var modeExpire = 0L

    // Défi en cours
    private var defi: Defi? = null
    private var suiviIR: SuiviIR? = null
    private var candidat: Pair<Agent, Float>? = null
    private var absences = 0
    private var debutIdentification = 0L
    private var detectionInitialeMs = 0L

    /** Type choisi à la main (ENTREE / SORTIE), valable 30 s ; null pour revenir à l'automatique. */
    @Synchronized
    fun choisirMode(type: String?) {
        mode = type
        modeExpire = horlogeMs() + DUREE_MODE_FORCE_MS
    }

    @Synchronized
    fun modeChoisi(): String? = mode?.takeIf { horlogeMs() <= modeExpire }

    /** « Ce n'est pas moi », pendant l'écran de succès. */
    @Synchronized
    fun annuler(): Boolean {
        val succes = etat as? EtatBorne.Succes ?: return false
        registre.annuler(succes.pointage)
        afficher(EtatBorne.Info(CodeInfo.CONTESTE, succes.agent), DUREE_INFO_MS, horlogeMs())
        return true
    }

    /**
     * @param visage visage principal de l'image, ou null
     * @param detectionMs durée de la détection YuNet sur cette image
     * @param image calculs à la demande sur l'image courante (signature, yeux, infrarouge)
     */
    @Synchronized
    fun traiter(visage: Visage?, detectionMs: Long, galerie: Galerie, image: MesuresImage): EtatBorne {
        val maintenant = horlogeMs()
        if (mode != null && maintenant > modeExpire) mode = null
        if (etat is EtatBorne.Succes || etat is EtatBorne.Info || etat is EtatBorne.Refus) {
            if (maintenant >= finEtat) retourAttente() else return etat
        }
        if (defi != null) return poursuivreDefi(visage, galerie, image, maintenant)

        val utilisable = visage != null && visage.largeur >= Parametres.TAILLE_MIN_POINTAGE &&
            visage.score >= Parametres.SCORE_MIN_DETECTION
        if (!utilisable) {
            retourAttente()
            return etat
        }
        if (stables == 0) debutPresence = maintenant
        stables++
        if (stables < Parametres.IMAGES_STABLES) {
            etat = EtatBorne.Analyse(stables.toFloat() / Parametres.IMAGES_STABLES)
            return etat
        }
        if (galerie.taille == 0) return afficher(EtatBorne.Info(CodeInfo.GALERIE_VIDE), DUREE_INFO_MS, maintenant)

        val debut = horlogeMs()
        val resultat = galerie.identifier(image.signature())
        val agent = resultat.matricule?.let { galerie.agents[it] }
        if (agent == null) {
            val fin = horlogeMs()
            // Journalisation limitée : un visage inconnu qui reste devant la caméra ne remplit pas la file.
            if (fin - dernierInconnu > DELAI_JOURNAL_INCONNU_MS) {
                registre.rejeter("VISAGE_INCONNU", null, resultat.score)
                dernierInconnu = fin
            }
            val mesures = Mesures(detectionMs, fin - debut, fin - debutPresence)
            return afficher(EtatBorne.Info(CodeInfo.INCONNU, mesures = mesures, score = resultat.score), DUREE_INFO_MS, fin)
        }
        if (registre.dejaPointe(agent.matricule)) {
            return afficher(EtatBorne.Info(CodeInfo.DEJA, agent), DUREE_INFO_MS, horlogeMs())
        }
        // Anti-fraude : défi de vivacité tiré au hasard, et contrôle infrarouge pendant toute sa durée.
        val p = parametres()
        candidat = agent to resultat.score
        debutIdentification = debut
        detectionInitialeMs = detectionMs
        absences = 0
        suiviIR = SuiviIR(p.ir).also { it.ajouter(image.verdictIR()) }
        val d = nouveauDefi(visage!!, image::yeuxOuverts, horlogeMs(), p.vivacite)
        defi = d
        return etatDefi(d, horlogeMs())
    }

    private fun poursuivreDefi(visage: Visage?, galerie: Galerie, image: MesuresImage, maintenant: Long): EtatBorne {
        val d = defi!!
        val (agent, score) = candidat!!
        if (visage == null) {
            // La personne est partie : défi abandonné, sans signalement (aucun pointage n'est fait).
            if (++absences > ABSENCES_MAX) retourAttente()
            return etat
        }
        absences = 0
        if (d.expire(maintenant)) {
            // Ni rotation ni clignement à temps. Visage rigide : photo ou écran. Sinon : consigne mal suivie.
            return if (d.amplitude < parametres().vivacite.amplitudePhoto) fraude(CodeFraude.PHOTO_OU_ECRAN, agent, score)
            else afficher(EtatBorne.Info(CodeInfo.VIVACITE_NON_PROUVEE, agent), DUREE_INFO_MS, maintenant)
        }
        suiviIR?.ajouter(image.verdictIR())
        if (!d.mettreAJour(visage, image::yeuxOuverts)) return etatDefi(d, maintenant)

        // Défi réussi. Revérification de l'identité : la personne n'a pas changé (même seuil que la borne Python).
        val scoreFinal = galerie.scoreAgent(agent.matricule, image.signature())
        if (scoreFinal < Parametres.SEUIL_SIMILARITE * 0.85f) return fraude(CodeFraude.CHANGEMENT_VISAGE, agent, scoreFinal)
        if (suiviIR?.refus() != null) return fraude(CodeFraude.INFRAROUGE, agent, score)

        val r = registre.enregistrer(agent, maxOf(score, scoreFinal), modeChoisi())
        val fin = horlogeMs()
        val mesures = Mesures(detectionInitialeMs, fin - debutIdentification, fin - debutPresence)
        terminerDefi()
        return when (r) {
            is ResultatPointage.Enregistre -> {
                mode = null
                afficher(EtatBorne.Succes(agent, r.pointage, r.horsRattachement, mesures), DUREE_SUCCES_MS, fin)
            }
            ResultatPointage.DejaPointe -> afficher(EtatBorne.Info(CodeInfo.DEJA, agent), DUREE_INFO_MS, fin)
            ResultatPointage.SiteNonAutorise ->
                afficher(EtatBorne.Info(CodeInfo.NON_AUTORISE, agent, mesures, scoreFinal), DUREE_INFO_MS, fin)
        }
    }

    private fun fraude(code: CodeFraude, agent: Agent, score: Float): EtatBorne {
        registre.rejeter(code.motif, agent.matricule, score)
        return afficher(EtatBorne.Refus(code), DUREE_REFUS_MS, horlogeMs())
    }

    private fun etatDefi(d: Defi, maintenant: Long): EtatBorne {
        etat = EtatBorne.Defi(d.type, d.direction, d.consigne, d.sensInverse,
            d.restantMs(maintenant).toFloat() / d.dureeMaxMs)
        return etat
    }

    private fun afficher(e: EtatBorne, dureeMs: Long, maintenant: Long): EtatBorne {
        terminerDefi()
        etat = e
        finEtat = maintenant + dureeMs
        stables = 0
        return e
    }

    private fun terminerDefi() {
        defi = null; suiviIR = null; candidat = null; absences = 0
    }

    private fun retourAttente() {
        terminerDefi()
        etat = EtatBorne.Attente
        stables = 0
    }

    companion object {
        const val DUREE_SUCCES_MS = 5_000L           // DUREE_SUCCES
        const val DUREE_INFO_MS = 4_000L             // DUREE_INFO
        const val DUREE_REFUS_MS = 20_000L           // DUREE_REFUS_MAX
        const val DELAI_JOURNAL_INCONNU_MS = 10_000L // DELAI_JOURNAL_INCONNU
        const val DUREE_MODE_FORCE_MS = 30_000L      // DUREE_MODE_FORCE
        const val ABSENCES_MAX = 20                  // images sans visage avant d'abandonner le défi
    }
}
