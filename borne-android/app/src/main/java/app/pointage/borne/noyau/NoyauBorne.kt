package app.pointage.borne.noyau

import app.pointage.borne.reconnaissance.Agent
import app.pointage.borne.reseau.EtatAgent
import app.pointage.borne.stockage.ENTREE
import app.pointage.borne.stockage.Horodatage
import app.pointage.borne.stockage.Pointage
import app.pointage.borne.stockage.SORTIE
import app.pointage.borne.stockage.Stockage
import app.pointage.borne.stockage.Tentative
import java.util.UUID

/** Issue d'une demande de pointage (ResultatPointage côté Python). */
sealed interface ResultatPointage {
    data class Enregistre(val pointage: Pointage, val horsRattachement: Boolean) : ResultatPointage
    data object DejaPointe : ResultatPointage
    data object SiteNonAutorise : ResultatPointage
}

/** Ce dont l'automate a besoin pour enregistrer : implémenté par [NoyauBorne], simulé dans les tests. */
interface Registre {
    fun dejaPointe(matricule: String): Boolean
    fun enregistrer(agent: Agent, score: Float, typeForce: String?): ResultatPointage
    fun annuler(pointage: Pointage)
    fun rejeter(motif: String, matricule: String?, score: Float)
}

/**
 * Logique métier de la borne, équivalent de NoyauTerminal (terminal/noyau.py) :
 * anti-rebond, autorisation multisite, type ENTRÉE / SORTIE, file locale.
 * Appels bloquants (base locale, et réseau pour l'état de l'agent) : depuis le fil d'analyse uniquement.
 */
class NoyauBorne(
    private val stockage: Stockage,
    private val siteId: () -> Int?,
    private val enLigne: () -> Boolean,
    /** État de l'agent selon le serveur, ou null si injoignable (délai court). */
    private val etatAgentDistant: (String) -> EtatAgent?,
    /** Appelé après chaque ajout dans la file : transmission immédiate si le réseau est disponible. */
    private val apresAjout: () -> Unit,
    private val maintenantMs: () -> Long = System::currentTimeMillis,
    private val monotoneMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val antiRebondMs: Long = ANTI_REBOND_MS,
) : Registre {
    private val derniers = HashMap<String, Long>()

    @Synchronized
    override fun dejaPointe(matricule: String): Boolean =
        derniers[matricule]?.let { monotoneMs() - it < antiRebondMs } ?: false

    override fun enregistrer(agent: Agent, score: Float, typeForce: String?): ResultatPointage {
        if (dejaPointe(agent.matricule)) return ResultatPointage.DejaPointe
        val site = siteId()
        if (!agent.autoriseSur(site)) {
            rejeter("SITE_NON_AUTORISE", agent.matricule, score)
            return ResultatPointage.SiteNonAutorise
        }
        val instant = maintenantMs()
        val pointage = Pointage(
            uuid = UUID.randomUUID().toString(),
            matricule = agent.matricule,
            horodatage = Horodatage.local(instant),
            instantMs = instant,
            type = typeForce ?: typeSuivant(agent.matricule, instant),
            score = Math.round(score * 10_000) / 10_000f,
            horsLigne = !enLigne(),
        )
        stockage.ajouterPointage(pointage)
        synchronized(this) { derniers[agent.matricule] = monotoneMs() }
        apresAjout()
        val horsRattachement = site != null && agent.siteRattachementId != null && agent.siteRattachementId != site
        return ResultatPointage.Enregistre(pointage, horsRattachement)
    }

    /** ENTRÉE ou SORTIE selon le dernier pointage du jour, quel que soit le site (local ou serveur). */
    fun typeSuivant(matricule: String, instant: Long = maintenantMs()): String {
        val candidats = mutableListOf<Pair<Long, String>>()
        stockage.dernierPointageDepuis(matricule, Horodatage.debutDuJour(instant))?.let { candidats += it.instantMs to it.type }
        if (enLigne()) {
            etatAgentDistant(matricule)?.let { e ->
                val quand = e.horodatage?.let(Horodatage::depuisServeur)
                if (e.dernierType != null && quand != null) candidats += quand to e.dernierType
            }
        }
        val dernier = candidats.maxByOrNull { it.first } ?: return ENTREE
        return if (dernier.second == ENTREE) SORTIE else ENTREE
    }

    /** « Ce n'est pas moi » : le pointage est annulé et la contestation tracée. */
    override fun annuler(pointage: Pointage) {
        stockage.annuler(pointage.uuid)
        synchronized(this) { derniers.remove(pointage.matricule) }
        rejeter("IDENTITE_CONTESTEE", pointage.matricule, pointage.score)
    }

    override fun rejeter(motif: String, matricule: String?, score: Float) {
        val instant = maintenantMs()
        stockage.ajouterTentative(Tentative(UUID.randomUUID().toString(), Horodatage.local(instant), motif, matricule,
            Math.round(score * 10_000) / 10_000f, !enLigne()))
        apresAjout()
    }

    companion object {
        const val ANTI_REBOND_MS = 60_000L  // anti_rebond_s de la borne Python
    }
}
