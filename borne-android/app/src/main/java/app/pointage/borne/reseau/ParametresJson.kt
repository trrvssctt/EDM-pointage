package app.pointage.borne.reseau

import app.pointage.borne.reconnaissance.ParametresAntiFraude
import app.pointage.borne.reconnaissance.ParametresIR
import app.pointage.borne.reconnaissance.ParametresVivacite
import org.json.JSONObject

/**
 * Réglages anti-fraude envoyés par le serveur dans GET /api/terminal/configuration, clé facultative
 * « anti_fraude » (ajout rétrocompatible proposé, pas encore implémenté côté serveur). Clé ou champ absent :
 * valeur par défaut de la borne. Exemple :
 *   "anti_fraude": {"vivacite": {"ecart_requis": 0.13, "duree_max_s": 10, "defis": ["tourner", "cligner"]},
 *                   "ir": {"actif": true, "obligatoire": true, "decalage_x": 0.02, "contraste_min": 12}}
 */
object ParametresJson {
    fun lire(j: JSONObject?): ParametresAntiFraude {
        if (j == null) return ParametresAntiFraude()
        val v = j.optJSONObject("vivacite") ?: JSONObject()
        val i = j.optJSONObject("ir") ?: JSONObject()
        val dv = ParametresVivacite()
        val di = ParametresIR()
        return ParametresAntiFraude(
            vivacite = ParametresVivacite(
                ecartRequis = v.optDouble("ecart_requis", dv.ecartRequis.toDouble()).toFloat().borne(0.05f, 0.4f),
                imagesConsecutives = v.optInt("images_consecutives", dv.imagesConsecutives).coerceIn(1, 15),
                dureeMaxMs = (v.optDouble("duree_max_s", dv.dureeMaxMs / 1000.0) * 1000).toLong().coerceIn(3_000, 30_000),
                retourFace = v.optBoolean("retour_face", dv.retourFace),
                amplitudePhoto = v.optDouble("amplitude_photo", dv.amplitudePhoto.toDouble()).toFloat().borne(0f, 0.3f),
                defis = v.optJSONArray("defis")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    ?.intersect(setOf("tourner", "cligner"))?.ifEmpty { null } ?: dv.defis,
            ),
            ir = ParametresIR(
                actif = i.optBoolean("actif", di.actif),
                obligatoire = i.optBoolean("obligatoire", di.obligatoire),
                decalageX = i.optDouble("decalage_x", 0.0).toFloat().borne(-0.5f, 0.5f),
                decalageY = i.optDouble("decalage_y", 0.0).toFloat().borne(-0.5f, 0.5f),
                echelle = i.optDouble("echelle", 1.0).toFloat().borne(0.3f, 3f),
                recouvrementMin = i.optDouble("recouvrement_min", di.recouvrementMin.toDouble()).toFloat().borne(0f, 1f),
                contrasteMin = i.optDouble("contraste_min", di.contrasteMin.toDouble()).toFloat().borne(0f, 128f),
                imagesConformesMin = i.optInt("images_conformes_min", di.imagesConformesMin).coerceIn(1, 30),
            ),
        )
    }

    /** Une valeur aberrante venue du réseau ne doit pas désactiver l'anti-fraude : on la ramène dans des bornes. */
    private fun Float.borne(min: Float, max: Float) = if (isNaN()) min else coerceIn(min, max)
}
