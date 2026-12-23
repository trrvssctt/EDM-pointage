package app.pointage.borne.reconnaissance

import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import okio.ByteString.Companion.decodeBase64

/** Agent connu de la borne (champs renvoyés par GET /api/terminal/galerie, sans les signatures). */
data class Agent(
    val matricule: String,
    val nom: String,
    val prenom: String,
    val siteRattachement: String,
    val siteRattachementId: Int?,
    val tousSites: Boolean,
    val sitesAutorises: Set<Int>,
) {
    /** Même règle que NoyauTerminal.autorise_ici (terminal/noyau.py). */
    fun autoriseSur(siteId: Int?): Boolean =
        tousSites || siteId == null || siteId == siteRattachementId || siteId in sitesAutorises

    val initiales: String get() = ((prenom.take(1)) + (nom.take(1))).uppercase().ifEmpty { "?" }
}

data class Identification(val matricule: String?, val score: Float)

/**
 * Identification 1:N, équivalent de la classe Galerie de common/moteur_facial.py.
 * Les signatures sont des vecteurs float32 normalisés : la similarité est un produit scalaire.
 * Elles ne restent qu'en mémoire (pas d'écriture sur disque à cette étape).
 */
class Galerie private constructor(
    val agents: Map<String, Agent>,
    private val vecteurs: Array<FloatArray>,
    private val proprietaires: Array<String>,
) {
    val taille: Int get() = agents.size

    fun identifier(vecteur: FloatArray, seuil: Float = Parametres.SEUIL_SIMILARITE): Identification {
        if (vecteurs.isEmpty()) return Identification(null, 0f)
        var meilleur = -1f
        var indice = 0
        for (i in vecteurs.indices) {
            val s = produitScalaire(vecteurs[i], vecteur)
            if (s > meilleur) { meilleur = s; indice = i }
        }
        return if (meilleur < seuil) Identification(null, meilleur) else Identification(proprietaires[indice], meilleur)
    }

    fun scoreAgent(matricule: String, vecteur: FloatArray): Float =
        vecteurs.indices.filter { proprietaires[it] == matricule }
            .maxOfOrNull { produitScalaire(vecteurs[it], vecteur) } ?: 0f

    companion object {
        val VIDE = Galerie(emptyMap(), emptyArray(), emptyArray())

        /** entrees : tableau "agents" de la réponse /api/terminal/galerie. */
        fun depuisJson(entrees: JSONArray): Galerie {
            val agents = LinkedHashMap<String, Agent>()
            val vecteurs = ArrayList<FloatArray>()
            val proprietaires = ArrayList<String>()
            for (i in 0 until entrees.length()) {
                val e = entrees.getJSONObject(i)
                val matricule = e.getString("matricule")
                val sites = e.optJSONArray("sites_autorises")
                agents[matricule] = Agent(
                    matricule = matricule,
                    nom = e.optString("nom"),
                    prenom = e.optString("prenom"),
                    siteRattachement = e.optString("site_rattachement"),
                    siteRattachementId = if (e.isNull("site_rattachement_id")) null else e.optInt("site_rattachement_id"),
                    tousSites = e.optBoolean("tous_sites", true),
                    sitesAutorises = (0 until (sites?.length() ?: 0)).map { sites!!.getInt(it) }.toSet(),
                )
                val gabarits = e.getJSONArray("gabarits")
                for (j in 0 until gabarits.length()) {
                    vecteurs += base64VersVecteur(gabarits.getString(j))
                    proprietaires += matricule
                }
            }
            return Galerie(agents, vecteurs.toTypedArray(), proprietaires.toTypedArray())
        }

        /** Équivalent de b64_vers_vecteur : float32 petit-boutiste (numpy, x86 et ARM). */
        fun base64VersVecteur(texte: String): FloatArray {
            // java.util.Base64 n'existe qu'à partir de l'API 26 : on passe par Okio (fourni avec OkHttp).
            val octets = texte.decodeBase64()?.toByteArray() ?: throw IllegalArgumentException("Signature non base64")
            require(octets.size == Parametres.DIMENSION * 4) { "Signature de ${octets.size} octets, ${Parametres.DIMENSION * 4} attendus" }
            val tampon = ByteBuffer.wrap(octets).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(Parametres.DIMENSION).also { tampon.get(it) }
        }

        fun produitScalaire(a: FloatArray, b: FloatArray): Float {
            var s = 0f
            for (i in a.indices) s += a[i] * b[i]
            return s
        }
    }
}
