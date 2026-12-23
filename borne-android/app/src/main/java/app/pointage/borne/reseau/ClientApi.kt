package app.pointage.borne.reseau

import app.pointage.borne.config.ConfigurationBorne
import app.pointage.borne.stockage.Pointage
import app.pointage.borne.stockage.Tentative
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class TerminalNonAutorise(message: String) : Exception(message)

data class InfosSite(
    val terminal: String,
    val siteNom: String,
    val siteId: Int?,
    /** Bloc « anti_fraude » brut de la configuration (null si le serveur ne l'envoie pas). */
    val antiFraudeJson: String? = null,
)

/** Réponse de GET /api/terminal/galerie : agents null si la version connue est à jour. */
data class ReponseGalerie(val version: String, val agents: JSONArray?)

/** Dernier pointage du jour connu du serveur (tous sites), pour déduire ENTRÉE / SORTIE. */
data class EtatAgent(val dernierType: String?, val horodatage: String?)

/** Réponse ResultatSynchro du serveur. */
data class ResultatSynchro(val acceptes: List<String>, val doublons: List<String>, val rejetes: Map<String, String>)

/** Version de la borne publiée sur le serveur (proposition d'ajout : GET /api/terminal/mise-a-jour). */
data class VersionDisponible(val versionCode: Int, val version: String, val sha256: String, val taille: Long)

/**
 * Mise à jour de l'APK pilotée par le serveur. Ajout rétrocompatible proposé, absent du serveur actuel :
 * une réponse 404 (ou 204) signifie « aucune mise à jour », et la borne continue normalement.
 */
interface ApiMiseAJour {
    fun versionDisponible(): VersionDisponible?
    /** Télécharge l'APK annoncé dans [destination] ; refuse plus de [tailleMax] octets. */
    fun telechargerApk(destination: java.io.File, tailleMax: Long)
}

/** Contrat de l'API centrale côté terminal (server/app/routers/terminal_api.py), sans modification. */
interface ApiTerminal {
    fun configuration(): InfosSite
    fun galerie(versionConnue: String): ReponseGalerie
    fun etatAgent(matricule: String): EtatAgent
    fun envoyerPointages(lot: List<Pointage>): ResultatSynchro
    fun envoyerTentatives(lot: List<Tentative>): ResultatSynchro
    fun envoyerAnnulations(uuids: List<String>): ResultatSynchro
}

/**
 * Implémentation OkHttp, sur le même contrat que terminal/synchronisation.py :
 * en-têtes X-Terminal-Key, X-Terminal-Version et X-Terminal-En-Attente.
 */
class ClientApi(
    private val config: ConfigurationBorne,
    private val enAttente: () -> Int,
) : ApiTerminal, ApiMiseAJour {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    // Appel synchrone pendant l'analyse d'un visage : il ne doit pas retarder le pointage.
    private val clientRapide = client.newBuilder().callTimeout(1500, TimeUnit.MILLISECONDS).build()

    override fun configuration(): InfosSite {
        val j = JSONObject(requete("GET", "/api/terminal/configuration"))
        return InfosSite(j.optString("terminal"), j.optString("site_nom"),
            if (j.isNull("site_id")) null else j.optInt("site_id"), j.optJSONObject("anti_fraude")?.toString())
    }

    override fun galerie(versionConnue: String): ReponseGalerie {
        val j = JSONObject(requete("GET", "/api/terminal/galerie?version=$versionConnue"))
        return ReponseGalerie(j.getString("version"), if (j.optBoolean("inchangee")) null else j.getJSONArray("agents"))
    }

    override fun etatAgent(matricule: String): EtatAgent {
        val j = JSONObject(requete("GET", "/api/terminal/etat-agent/$matricule", rapide = true))
        return EtatAgent(j.optString("dernier_type").takeUnless { j.isNull("dernier_type") },
            j.optString("horodatage").takeUnless { j.isNull("horodatage") })
    }

    override fun envoyerPointages(lot: List<Pointage>) = envoyer("/api/terminal/pointages", JSONObject().put("pointages",
        JSONArray(lot.map {
            JSONObject().put("uuid", it.uuid).put("matricule", it.matricule).put("horodatage", it.horodatage)
                .put("type", it.type).put("score", it.score.toDouble()).put("hors_ligne", it.horsLigne)
        })))

    override fun envoyerTentatives(lot: List<Tentative>) = envoyer("/api/terminal/tentatives", JSONObject().put("tentatives",
        JSONArray(lot.map {
            JSONObject().put("uuid", it.uuid).put("horodatage", it.horodatage).put("motif", it.motif)
                .put("matricule_suppose", it.matriculeSuppose ?: JSONObject.NULL)
                .put("score", it.score.toDouble()).put("hors_ligne", it.horsLigne)
        })))

    override fun envoyerAnnulations(uuids: List<String>) =
        envoyer("/api/terminal/annulations", JSONObject().put("uuids", JSONArray(uuids)))

    override fun versionDisponible(): VersionDisponible? {
        val texte = requete("GET", "/api/terminal/mise-a-jour", facultatif = true) ?: return null
        val j = JSONObject(texte)
        if (!j.has("version_code")) return null
        return VersionDisponible(j.getInt("version_code"), j.optString("version"), j.getString("sha256").lowercase(),
            j.getLong("taille"))
    }

    override fun telechargerApk(destination: java.io.File, tailleMax: Long) {
        client.newCall(construire("GET", "/api/terminal/mise-a-jour/apk", null)).execute().use { r ->
            if (r.code == 401 || r.code == 403) throw TerminalNonAutorise("Terminal non autorisé")
            if (!r.isSuccessful) throw IOException("Réponse ${r.code}")
            val corps = r.body ?: throw IOException("Réponse vide")
            corps.byteStream().use { entree ->
                destination.outputStream().use { sortie ->
                    val tampon = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = entree.read(tampon)
                        if (n < 0) break
                        total += n
                        if (total > tailleMax) throw IOException("Fichier trop volumineux")
                        sortie.write(tampon, 0, n)
                    }
                }
            }
        }
    }

    private fun envoyer(chemin: String, corps: JSONObject): ResultatSynchro {
        val j = JSONObject(requete("POST", chemin, corps))
        val rejetes = j.getJSONObject("rejetes")
        return ResultatSynchro(liste(j.getJSONArray("acceptes")), liste(j.getJSONArray("doublons")),
            rejetes.keys().asSequence().associateWith { rejetes.getString(it) })
    }

    private fun liste(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    private fun requete(methode: String, chemin: String, corps: JSONObject? = null, rapide: Boolean = false): String =
        requete(methode, chemin, corps, rapide, facultatif = false)!!

    /** facultatif : une route absente du serveur (404) ou sans contenu (204) donne null au lieu d'une erreur. */
    private fun requete(methode: String, chemin: String, corps: JSONObject? = null, rapide: Boolean = false,
                        facultatif: Boolean): String? {
        val requete = construire(methode, chemin, corps)
        (if (rapide) clientRapide else client).newCall(requete).execute().use { r ->
            // Messages génériques : ni adresse ni détail technique à l'écran (section 8 du brief).
            if (r.code == 401 || r.code == 403) throw TerminalNonAutorise("Terminal non autorisé")
            if (facultatif && (r.code == 404 || r.code == 204)) return null
            if (!r.isSuccessful) throw IOException("Réponse ${r.code}")
            return r.body?.string() ?: "{}"
        }
    }

    private fun construire(methode: String, chemin: String, corps: JSONObject?): Request =
        Request.Builder()
            .url(config.urlServeur.trimEnd('/') + chemin)
            .header("X-Terminal-Key", config.cleApi)
            .header("X-Terminal-Version", VERSION)
            .header("X-Terminal-En-Attente", enAttente().toString())
            .method(methode, corps?.toString()?.toRequestBody(JSON))
            .build()

    companion object {
        val VERSION = "android-" + app.pointage.borne.BuildConfig.VERSION_NAME
        private val JSON = "application/json".toMediaType()
    }
}
