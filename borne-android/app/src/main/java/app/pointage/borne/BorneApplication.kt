package app.pointage.borne

import android.app.Application
import android.os.SystemClock
import android.util.Log
import app.pointage.borne.kiosque.EtatMiseAJour
import app.pointage.borne.kiosque.Kiosque
import app.pointage.borne.kiosque.MiseAJour
import app.pointage.borne.kiosque.Relance
import app.pointage.borne.kiosque.Veille
import app.pointage.borne.reseau.ApiMiseAJour
import kotlinx.coroutines.delay
import app.pointage.borne.config.CoffreConfiguration
import app.pointage.borne.config.ConfigurationBorne
import app.pointage.borne.noyau.NoyauBorne
import app.pointage.borne.reconnaissance.Galerie
import app.pointage.borne.reconnaissance.ParametresAntiFraude
import app.pointage.borne.reseau.ParametresJson
import org.json.JSONObject
import app.pointage.borne.reseau.ApiTerminal
import app.pointage.borne.reseau.ClientApi
import app.pointage.borne.stockage.BaseLocale
import app.pointage.borne.stockage.CacheLocal
import app.pointage.borne.stockage.Stockage
import app.pointage.borne.stockage.StockageRoom
import app.pointage.borne.synchro.EtatSynchro
import app.pointage.borne.synchro.SynchroWorker
import app.pointage.borne.synchro.Synchroniseur
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class BorneApplication : Application() {
    lateinit var conteneur: Conteneur
        private set

    override fun onCreate() {
        super.onCreate()
        Relance.installer(this)
        conteneur = Conteneur(this)
        if (Kiosque.appliquerPolitique(this)) Veille.programmer(this)
    }
}

/**
 * Objets partagés par l'écran et par la synchronisation en arrière-plan (WorkManager),
 * qui doivent survivre à l'activité : file locale, galerie, synchroniseur.
 */
class Conteneur(private val application: Application) {
    val coffre = CoffreConfiguration(application)
    private val base = BaseLocale.ouvrir(application)
    val stockage: Stockage = StockageRoom(base)
    private val cache = CacheLocal(application)
    private var portee: CoroutineScope? = null

    @Volatile var galerie: Galerie = Galerie.VIDE
        private set
    @Volatile private var api: ApiTerminal? = null
    @Volatile var synchro: Synchroniseur? = null
        private set

    private val _etatSynchro = MutableStateFlow(EtatSynchro())
    @Volatile private var antiFraude: Pair<String?, ParametresAntiFraude> = null to ParametresAntiFraude()

    /** Réglages anti-fraude reçus du serveur (ou mis en cache), sinon valeurs par défaut de la borne. */
    fun parametresAntiFraude(): ParametresAntiFraude {
        val json = _etatSynchro.value.infos?.antiFraudeJson
        val connu = antiFraude
        if (connu.first == json) return connu.second
        val lus = runCatching { ParametresJson.lire(json?.let(::JSONObject)) }.getOrDefault(ParametresAntiFraude())
        antiFraude = json to lus
        return lus
    }
    val etatSynchro: StateFlow<EtatSynchro> = _etatSynchro.asStateFlow()

    /** Dernière activité à l'écran (horloge monotone) : une mise à jour ne s'installe pas pendant un pointage. */
    @Volatile private var derniereActivite = 0L
    fun signalerActivite() { derniereActivite = SystemClock.elapsedRealtime() }

    val miseAJour = MiseAJour(application, { api as? ApiMiseAJour },
        inactive = { SystemClock.elapsedRealtime() - derniereActivite > INACTIVITE_AVANT_MISE_A_JOUR_MS },
        journal = { Log.w(TAG, it) }).also { it.nettoyer() }

    val noyau = NoyauBorne(
        stockage = stockage,
        siteId = { synchro?.siteId },
        enLigne = { synchro?.enLigne == true },
        etatAgentDistant = { matricule -> runCatching { api?.etatAgent(matricule) }.getOrNull() },
        apresAjout = {
            synchro?.rafraichirCompteur()
            synchro?.declencher()
            SynchroWorker.programmerEnvoi(application) // envoi garanti dès que le réseau revient
        },
    )

    /** À appeler hors du fil principal : déchiffre la galerie en cache et lance la synchronisation. */
    @Synchronized
    fun demarrer(): Boolean {
        if (synchro != null) return true
        val config = coffre.charger() ?: return false
        val cachee = cache.chargerGalerie()
        cachee?.let { galerie = Galerie.depuisJson(it.second) }
        val client = ClientApi(config, stockage::nbEnAttente).also { api = it }
        val s = Synchroniseur(client, stockage, cache, cachee?.first ?: "", cache.chargerSite(),
            surNouvelleGalerie = { agents -> galerie = Galerie.depuisJson(agents) },
            journal = { Log.w(TAG, it) })
        synchro = s
        val p = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { portee = it }
        p.launch { s.etat.collect { _etatSynchro.value = it } }
        p.launch { s.boucle() }
        p.launch {
            delay(DELAI_PREMIERE_VERIFICATION_MS)
            while (true) {
                val etat = miseAJour.verifier()
                delay(if (etat == EtatMiseAJour.TELECHARGEE) 60_000 else INTERVALLE_MISE_A_JOUR_MS)
            }
        }
        SynchroWorker.programmerPeriodique(application)
        Log.i(TAG, "Borne démarrée, ${galerie.taille} agents en cache")
        return true
    }

    @Synchronized
    fun configurer(config: ConfigurationBorne) {
        coffre.enregistrer(config)
    }

    /**
     * Retrait ou reconfiguration : efface la clé, la galerie, l'identité du site et la file locale
     * (section 8 du brief). Proposé seulement quand le serveur refuse le terminal (clé révoquée).
     */
    @Synchronized
    fun reinitialiser() {
        portee?.cancel(); portee = null
        synchro = null; api = null
        galerie = Galerie.VIDE
        SynchroWorker.annuler(application)
        coffre.effacer()
        cache.effacer()
        stockage.toutEffacer()
        miseAJour.nettoyer()
        _etatSynchro.value = EtatSynchro()
    }

    /** Menu technicien : la clé du terminal sert de code d'accès (aucun autre secret sur la borne). */
    fun cleValide(saisie: String): Boolean {
        val cle = coffre.charger()?.cleApi ?: return false
        return java.security.MessageDigest.isEqual(saisie.trim().toByteArray(), cle.toByteArray())
    }

    private companion object {
        const val TAG = "Borne"
        const val INACTIVITE_AVANT_MISE_A_JOUR_MS = 60_000L
        const val DELAI_PREMIERE_VERIFICATION_MS = 2 * 60_000L
        const val INTERVALLE_MISE_A_JOUR_MS = 6 * 3600_000L
    }
}
