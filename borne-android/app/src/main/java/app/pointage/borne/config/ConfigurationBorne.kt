package app.pointage.borne.config

import android.content.Context
import android.util.Base64
import app.pointage.borne.BuildConfig
import app.pointage.borne.stockage.Chiffreur

/** Adresse de l'API et clé du terminal, saisies au provisionnement (jamais intégrées à l'APK). */
data class ConfigurationBorne(val urlServeur: String, val cleApi: String) {
    companion object {
        /** Renvoie un message d'erreur lisible, ou null si les valeurs sont acceptables. */
        fun verifier(url: String, cle: String): String? {
            val u = url.trim()
            if (!u.startsWith("https://") && !(BuildConfig.DEBUG && u.startsWith("http://")))
                return "L'adresse doit commencer par https://"
            if (u.length < 12) return "Adresse incomplète"
            if (!cle.trim().startsWith("edmt_") || cle.trim().length < 20) return "Clé de terminal invalide"
            return null
        }
    }
}

/** Conserve la configuration ; la clé d'API est chiffrée par une clé de l'Android Keystore (section 8 du brief). */
class CoffreConfiguration(contexte: Context) {
    private val preferences = contexte.getSharedPreferences("configuration", Context.MODE_PRIVATE)
    private val chiffreur = Chiffreur("configuration-borne")

    fun charger(): ConfigurationBorne? {
        val url = preferences.getString(URL, null) ?: return null
        val chiffree = preferences.getString(CLE, null) ?: return null
        return runCatching {
            ConfigurationBorne(url, String(chiffreur.dechiffrer(Base64.decode(chiffree, Base64.NO_WRAP))))
        }.getOrNull()
    }

    fun enregistrer(config: ConfigurationBorne) {
        val cle = Base64.encodeToString(chiffreur.chiffrer(config.cleApi.trim().toByteArray()), Base64.NO_WRAP)
        preferences.edit().putString(URL, config.urlServeur.trim().trimEnd('/')).putString(CLE, cle).apply()
    }

    fun effacer() {
        preferences.edit().clear().apply()
        chiffreur.detruireCle()
    }

    private companion object {
        const val URL = "url_serveur"
        const val CLE = "cle_api"
    }
}
