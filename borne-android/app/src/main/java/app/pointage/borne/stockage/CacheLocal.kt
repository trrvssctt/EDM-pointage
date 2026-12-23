package app.pointage.borne.stockage

import android.content.Context
import app.pointage.borne.reseau.InfosSite
import app.pointage.borne.synchro.CacheSynchro
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Ce qu'il faut pour fonctionner hors ligne dès le démarrage : identité du site (non secrète)
 * et galerie des signatures, chiffrée par une clé du Keystore et déchiffrée uniquement en mémoire.
 */
class CacheLocal(contexte: Context) : CacheSynchro {
    private val dossier = File(contexte.noBackupFilesDir, "cache").apply { mkdirs() }
    private val fichierGalerie = File(dossier, "galerie.chiffree")
    private val preferences = contexte.getSharedPreferences("site", Context.MODE_PRIVATE)
    private val chiffreur = Chiffreur("cache-galerie")

    override fun sauverGalerie(version: String, agents: JSONArray) {
        val contenu = JSONObject().put("version", version).put("agents", agents).toString().toByteArray()
        val temporaire = File(dossier, "galerie.tmp")
        temporaire.writeBytes(chiffreur.chiffrer(contenu))
        temporaire.renameTo(fichierGalerie)
    }

    /** (version, agents) ou null si absente ou illisible (clé détruite, fichier corrompu). */
    fun chargerGalerie(): Pair<String, JSONArray>? = runCatching {
        val j = JSONObject(String(chiffreur.dechiffrer(fichierGalerie.readBytes())))
        j.getString("version") to j.getJSONArray("agents")
    }.getOrNull()

    override fun sauverSite(infos: InfosSite) {
        preferences.edit().putString("terminal", infos.terminal).putString("site_nom", infos.siteNom)
            .putInt("site_id", infos.siteId ?: -1).putString("anti_fraude", infos.antiFraudeJson).apply()
    }

    fun chargerSite(): InfosSite? {
        val terminal = preferences.getString("terminal", null) ?: return null
        return InfosSite(terminal, preferences.getString("site_nom", "") ?: "",
            preferences.getInt("site_id", -1).takeIf { it >= 0 }, preferences.getString("anti_fraude", null))
    }

    fun effacer() {
        fichierGalerie.delete()
        preferences.edit().clear().apply()
        chiffreur.detruireCle()
    }
}
