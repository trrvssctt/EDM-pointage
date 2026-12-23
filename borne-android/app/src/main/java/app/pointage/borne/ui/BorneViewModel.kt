package app.pointage.borne.ui

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.pointage.borne.BorneApplication
import app.pointage.borne.BuildConfig
import app.pointage.borne.kiosque.EtatMiseAJour
import app.pointage.borne.kiosque.Kiosque
import kotlinx.coroutines.withContext
import app.pointage.borne.camera.Trame
import app.pointage.borne.config.ConfigurationBorne
import app.pointage.borne.reconnaissance.Automate
import app.pointage.borne.reconnaissance.EtatBorne
import app.pointage.borne.reconnaissance.AnalyseurIR
import app.pointage.borne.reconnaissance.Boite
import app.pointage.borne.reconnaissance.ControleIR
import app.pointage.borne.reconnaissance.DetecteurYeux
import app.pointage.borne.reconnaissance.MesuresImage
import app.pointage.borne.reconnaissance.MoteurFacial
import app.pointage.borne.reconnaissance.Parametres
import app.pointage.borne.reconnaissance.VerdictIR
import app.pointage.borne.reseau.ClientApi
import app.pointage.borne.reseau.TerminalNonAutorise
import app.pointage.borne.synchro.EtatSynchro
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.opencv.android.OpenCVLoader

data class EcranEtat(
    val configuree: Boolean = false,
    /** Provisionnement : test de connexion en cours, ou dernière erreur à afficher. */
    val verificationEnCours: Boolean = false,
    val erreurConfiguration: String? = null,
    val moteurPret: Boolean = false,
    val erreurMoteur: String? = null,
    val synchro: EtatSynchro = EtatSynchro(),
    val nbAgents: Int = 0,
    val borne: EtatBorne = EtatBorne.Attente,
    /** Type choisi à la main, ou null : il est alors déduit du dernier pointage du jour. */
    val modeChoisi: String? = null,
)

class BorneViewModel(application: Application) : AndroidViewModel(application) {
    private val conteneur = (application as BorneApplication).conteneur
    private val _etat = MutableStateFlow(EcranEtat(configuree = conteneur.coffre.charger() != null))
    val etat: StateFlow<EcranEtat> = _etat.asStateFlow()

    @Volatile private var moteur: MoteurFacial? = null
    @Volatile private var yeux: DetecteurYeux? = null
    @Volatile private var analyseurIR: AnalyseurIR? = null
    private val automate = Automate(conteneur.noyau, { SystemClock.elapsedRealtime() }, conteneur::parametresAntiFraude)

    init {
        viewModelScope.launch(Dispatchers.Default) { chargerMoteur() }
        viewModelScope.launch(Dispatchers.IO) { conteneur.demarrer() }
        viewModelScope.launch {
            conteneur.etatSynchro.collect { s ->
                _etat.update { it.copy(synchro = s, nbAgents = conteneur.galerie.taille) }
            }
        }
    }

    /**
     * Enregistre la configuration seulement si le serveur répond et accepte la clé :
     * une faute de frappe dans l'adresse est signalée tout de suite, pas découverte plus tard.
     */
    fun configurer(url: String, cle: String) {
        ConfigurationBorne.verifier(url, cle)?.let { e -> _etat.update { it.copy(erreurConfiguration = e) }; return }
        if (_etat.value.verificationEnCours) return
        _etat.update { it.copy(verificationEnCours = true, erreurConfiguration = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val config = ConfigurationBorne(url.trim().trimEnd('/'), cle.trim())
            val erreur = try {
                ClientApi(config) { 0 }.configuration()
                null
            } catch (e: TerminalNonAutorise) {
                "Clé refusée par le serveur : vérifiez la clé du terminal."
            } catch (e: Exception) {
                "Serveur injoignable : vérifiez l'adresse et la connexion réseau."
            }
            if (erreur == null) {
                conteneur.configurer(config)
                conteneur.demarrer()
            }
            _etat.update { it.copy(verificationEnCours = false, erreurConfiguration = erreur, configuree = erreur == null) }
        }
    }

    fun reinitialiser() {
        _etat.update { EcranEtat(moteurPret = it.moteurPret) }
        viewModelScope.launch(Dispatchers.IO) { conteneur.reinitialiser() }
    }

    /** Actions de l'écran tactile, exécutées hors du fil principal (l'automate peut attendre le réseau). */
    fun choisirMode(type: String) = viewModelScope.launch(Dispatchers.Default) {
        automate.choisirMode(if (automate.modeChoisi() == type) null else type)
        publier(automate.etat)
    }

    fun annuler() = viewModelScope.launch(Dispatchers.Default) {
        automate.annuler()
        publier(automate.etat)
    }

    private suspend fun chargerMoteur() {
        try {
            check(OpenCVLoader.initLocal()) { "OpenCV indisponible" }
            val dossier = MoteurFacial.preparerModeles(getApplication())
            val m = MoteurFacial(dossier)
            yeux = DetecteurYeux(java.io.File(dossier, Parametres.CASCADE_YEUX))
            analyseurIR = AnalyseurIR(m)
            moteur = m
            _etat.update { it.copy(moteurPret = true) }
        } catch (e: Exception) {
            Log.e(TAG, "Chargement du moteur impossible", e)
            _etat.update { it.copy(erreurMoteur = "Moteur de reconnaissance indisponible") }
        }
    }

    /** Appelé par la caméra sur son propre fil, une image à la fois. */
    fun analyser(trame: Trame) {
        val m = moteur ?: return
        val image = trame.rgb
        val t0 = SystemClock.elapsedRealtime()
        val visage = m.visagePrincipal(image)
        val detectionMs = SystemClock.elapsedRealtime() - t0
        val mesures = object : MesuresImage {
            override fun signature() = m.gabarit(image, visage!!)
            override fun yeuxOuverts() = yeux?.yeuxOuverts(image, visage!!) ?: 0
            override fun verdictIR(): VerdictIR {
                val ir = trame.ir ?: return VerdictIR.INDISPONIBLE
                val p = conteneur.parametresAntiFraude().ir
                val boite = Boite.de(visage!!, image.cols(), image.rows())
                val mesure = analyseurIR?.mesurer(ir, ControleIR.recaler(boite, p))
                return ControleIR.evaluer(boite, mesure, p)
            }
        }
        publier(automate.traiter(visage, detectionMs, conteneur.galerie, mesures))
    }

    private fun publier(borne: EtatBorne) {
        if (borne != EtatBorne.Attente) conteneur.signalerActivite()
        _etat.update { it.copy(borne = borne, nbAgents = conteneur.galerie.taille, modeChoisi = automate.modeChoisi()) }
    }

    // --- Menu technicien ---

    private var echecsTechnicien = 0
    private var technicienBloqueJusqua = 0L

    /** null si la clé est bonne ; sinon le message à afficher. Cinq erreurs bloquent l'accès 5 minutes. */
    fun ouvrirTechnicien(cle: String): String? {
        val maintenant = SystemClock.elapsedRealtime()
        if (maintenant < technicienBloqueJusqua) return "Trop d'essais. Réessayez dans quelques minutes."
        if (conteneur.cleValide(cle)) { echecsTechnicien = 0; return null }
        if (++echecsTechnicien >= 5) { echecsTechnicien = 0; technicienBloqueJusqua = maintenant + 5 * 60_000 }
        Log.w(TAG, "Accès technicien refusé")
        return "Clé incorrecte."
    }

    fun infosTechnicien(): List<Pair<String, String>> {
        val app = getApplication<Application>()
        val s = _etat.value.synchro
        return listOf(
            "Version" to BuildConfig.VERSION_NAME,
            "Terminal" to (s.infos?.terminal ?: "–"),
            "Agents en mémoire" to conteneur.galerie.taille.toString(),
            "En attente d'envoi" to s.nbEnAttente.toString(),
            "Réseau" to s.reseau.name.lowercase().replace('_', ' '),
            "Mode kiosque" to when {
                Kiosque.verrouille(app) -> "verrouillé"
                Kiosque.proprietaire(app) -> "Device Owner, non verrouillé"
                else -> "non disponible (pas Device Owner)"
            },
        )
    }

    fun synchroniserMaintenant() { conteneur.synchro?.declencher() }

    suspend fun rechercherMiseAJour(): String = withContext(Dispatchers.IO) {
        when (conteneur.miseAJour.verifier(immediat = true)) {
            EtatMiseAJour.AUCUNE -> "Aucune mise à jour publiée."
            EtatMiseAJour.A_JOUR -> "La borne est à jour."
            EtatMiseAJour.TELECHARGEE -> "Mise à jour téléchargée."
            EtatMiseAJour.INSTALLATION_LANCEE -> "Installation en cours : la borne va redémarrer."
            EtatMiseAJour.REFUSEE -> "Mise à jour refusée : fichier non conforme."
            EtatMiseAJour.ERREUR -> "Serveur injoignable."
        }
    }

    fun desactiverAdb(): Boolean = Kiosque.desactiverAdb(getApplication())

    /** Retrait de la borne (brief, section 8) : données effacées, puis abandon du mode Device Owner. */
    fun retirer() {
        _etat.update { EcranEtat(moteurPret = it.moteurPret) }
        viewModelScope.launch(Dispatchers.IO) {
            conteneur.reinitialiser()
            Kiosque.retirer(getApplication())
        }
    }

    private companion object {
        const val TAG = "Borne"
    }
}
