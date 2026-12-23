package app.pointage.borne.synchro

import app.pointage.borne.reseau.ApiTerminal
import app.pointage.borne.reseau.InfosSite
import app.pointage.borne.reseau.TerminalNonAutorise
import app.pointage.borne.stockage.Stockage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext

enum class Reseau { CONNEXION, EN_LIGNE, SYNCHRO, HORS_LIGNE, REFUSE }

data class EtatSynchro(
    val reseau: Reseau = Reseau.CONNEXION,
    val infos: InfosSite? = null,
    val nbEnAttente: Int = 0,
    val derniereSynchroMs: Long? = null,
)

/** Persistance de la galerie et de l'identité du site entre deux démarrages (implémentée par CacheLocal). */
interface CacheSynchro {
    fun sauverGalerie(version: String, agents: JSONArray)
    fun sauverSite(infos: InfosSite)
}

/**
 * Cycle de synchronisation, équivalent de Synchroniseur.cycle() (terminal/synchronisation.py) :
 * identité du site, galerie versionnée, puis envoi des files par lots de 200.
 * L'envoi est idempotent : le serveur reconnaît chaque événement à son UUID, un renvoi produit un « doublon ».
 * Appelé par la boucle de l'application (toutes les 10 s, ou aussitôt après un pointage) et par
 * [SynchroWorker] quand le réseau revient ; un verrou empêche deux cycles simultanés.
 */
class Synchroniseur(
    private val api: ApiTerminal,
    private val stockage: Stockage,
    private val cache: CacheSynchro,
    versionGalerie: String,
    infosConnues: InfosSite?,
    private val surNouvelleGalerie: (JSONArray) -> Unit,
    private val horlogeMs: () -> Long = System::currentTimeMillis,
    /** Journal technique : type d'erreur seulement, jamais d'adresse ni de clé (section 8 du brief). */
    private val journal: (String) -> Unit = {},
) {
    private val verrou = ReentrantLock()
    private val reveil = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var versionGalerie = versionGalerie
    private val _etat = MutableStateFlow(EtatSynchro(infos = infosConnues))
    val etat: StateFlow<EtatSynchro> = _etat.asStateFlow()

    val enLigne: Boolean get() = _etat.value.reseau.let { it == Reseau.EN_LIGNE || it == Reseau.SYNCHRO }
    val siteId: Int? get() = _etat.value.infos?.siteId

    /** Un cycle complet. Ne lève pas d'exception : l'issue est reflétée dans [etat]. Renvoie true si en ligne. */
    fun cycle(): Boolean = verrou.withLock {
        try {
            val infos = api.configuration()
            cache.sauverSite(infos)
            _etat.update { it.copy(infos = infos) }

            val galerie = api.galerie(versionGalerie)
            if (galerie.agents != null) {
                cache.sauverGalerie(galerie.version, galerie.agents)
                versionGalerie = galerie.version
                surNouvelleGalerie(galerie.agents)
            }

            if (stockage.nbEnAttente() > 0) _etat.update { it.copy(reseau = Reseau.SYNCHRO) }
            envoyerFiles()
            stockage.purger(horlogeMs() - CONSERVATION_MS)
            _etat.update { it.copy(reseau = Reseau.EN_LIGNE, derniereSynchroMs = horlogeMs()) }
            true
        } catch (e: TerminalNonAutorise) {
            if (_etat.value.reseau != Reseau.REFUSE) journal("Terminal refusé par le serveur")
            _etat.update { it.copy(reseau = Reseau.REFUSE) }
            false
        } catch (e: IOException) {
            horsLigne(e)
        } catch (e: JSONException) {
            horsLigne(e)
        } finally {
            _etat.update { it.copy(nbEnAttente = stockage.nbEnAttente()) }
        }
    }

    private fun horsLigne(e: Exception): Boolean {
        if (_etat.value.reseau != Reseau.HORS_LIGNE) journal("Serveur injoignable : ${e.javaClass.simpleName}")
        _etat.update { it.copy(reseau = Reseau.HORS_LIGNE) }
        return false
    }

    private fun envoyerFiles() {
        while (true) {
            val lot = stockage.pointagesEnAttente(TAILLE_LOT)
            if (lot.isEmpty()) break
            val r = api.envoyerPointages(lot)
            stockage.marquerPointages(r.acceptes + r.doublons, r.rejetes)
            _etat.update { it.copy(nbEnAttente = stockage.nbEnAttente()) }
            if (lot.size < TAILLE_LOT) break
        }
        while (true) {
            val lot = stockage.tentativesEnAttente(TAILLE_LOT)
            if (lot.isEmpty()) break
            val r = api.envoyerTentatives(lot)
            stockage.marquerTentatives(r.acceptes + r.doublons)
            if (lot.size < TAILLE_LOT) break
        }
        while (true) {
            val lot = stockage.annulationsEnAttente(TAILLE_LOT)
            if (lot.isEmpty()) break
            val r = api.envoyerAnnulations(lot)
            // Une annulation refusée (pointage inconnu, autre terminal) ne réussira jamais : on ne la renvoie pas.
            stockage.marquerAnnulations(r.acceptes + r.doublons + r.rejetes.keys)
            if (lot.size < TAILLE_LOT) break
        }
    }

    /** Transmission immédiate (après un pointage), sans attendre la fin de l'intervalle. */
    fun declencher() {
        reveil.trySend(Unit)
    }

    /** Mis à jour après un ajout local, pour l'affichage. */
    fun rafraichirCompteur() = _etat.update { it.copy(nbEnAttente = stockage.nbEnAttente()) }

    /** Boucle de l'application tant qu'elle tourne. */
    suspend fun boucle(intervalleMs: Long = INTERVALLE_MS) {
        while (coroutineContext.isActive) {
            cycle()
            withTimeoutOrNull(intervalleMs) { reveil.receive() }
        }
    }

    companion object {
        const val TAILLE_LOT = 200
        const val INTERVALLE_MS = 10_000L                       // intervalle_synchro_s de la borne Python
        const val CONSERVATION_MS = 30L * 24 * 3600 * 1000      // éléments transmis gardés 30 jours puis purgés
    }
}
