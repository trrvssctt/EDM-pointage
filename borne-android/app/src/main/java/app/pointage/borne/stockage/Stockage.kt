package app.pointage.borne.stockage

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

const val ENTREE = "ENTREE"
const val SORTIE = "SORTIE"

/** Pointage tel qu'envoyé à POST /api/terminal/pointages (schéma PointageTerminal du serveur). */
data class Pointage(
    val uuid: String,
    val matricule: String,
    val horodatage: String,   // ISO 8601 local avec fuseau, ex. 2026-12-21T08:02:11+00:00
    val instantMs: Long,      // même instant, pour les requêtes locales (« pointages du jour »)
    val type: String,         // ENTREE | SORTIE
    val score: Float,
    val horsLigne: Boolean,
)

/** Tentative rejetée, envoyée à POST /api/terminal/tentatives (schéma TentativeTerminal). */
data class Tentative(
    val uuid: String,
    val horodatage: String,
    val motif: String,
    val matriculeSuppose: String?,
    val score: Float,
    val horsLigne: Boolean,
)

/**
 * File d'attente locale de la borne, équivalent de terminal/stockage_local.py.
 * États d'un pointage : 0 en attente, 1 transmis, 2 refusé par le serveur, 3 annulé avant envoi.
 */
interface Stockage {
    fun ajouterPointage(p: Pointage)
    fun ajouterTentative(t: Tentative)

    /** « Ce n'est pas moi » : retire le pointage de la file, ou programme son annulation côté serveur. */
    fun annuler(uuid: String)

    /** Dernier pointage non annulé de l'agent depuis l'instant donné (début du jour). */
    fun dernierPointageDepuis(matricule: String, depuisMs: Long): Pointage?

    fun pointagesEnAttente(limite: Int): List<Pointage>
    fun tentativesEnAttente(limite: Int): List<Tentative>
    fun annulationsEnAttente(limite: Int): List<String>

    fun marquerPointages(transmis: Collection<String>, refuses: Map<String, String>)
    fun marquerTentatives(transmises: Collection<String>)
    fun marquerAnnulations(traitees: Collection<String>)

    fun nbEnAttente(): Int

    /** Supprime les éléments déjà traités plus anciens que l'instant donné (rotation locale). */
    fun purger(avantMs: Long)

    fun toutEffacer()
}

/** Formats d'heure compatibles avec l'API (java.time n'existe qu'à partir de l'API 26). */
object Horodatage {
    /** Heure locale avec fuseau, comme horodatage_local() côté Python. */
    fun local(instantMs: Long, fuseau: TimeZone = TimeZone.getDefault()): String {
        val base = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = fuseau }.format(instantMs)
        // Décalage écrit à la main : « XXX » donnerait « Z » en UTC (Bamako), Python écrit « +00:00 ».
        val minutes = fuseau.getOffset(instantMs) / 60_000
        val signe = if (minutes < 0) '-' else '+'
        return "%s%c%02d:%02d".format(Locale.US, base, signe, Math.abs(minutes) / 60, Math.abs(minutes) % 60)
    }

    /** Heure du serveur, sans fuseau (heure locale du serveur), ex. 2026-12-21T08:02:11. */
    fun depuisServeur(texte: String, fuseau: TimeZone = TimeZone.getDefault()): Long? = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = fuseau }
            .parse(texte.take(19))!!.time
    }.getOrNull()

    fun debutDuJour(instantMs: Long, fuseau: TimeZone = TimeZone.getDefault()): Long {
        val c = java.util.Calendar.getInstance(fuseau).apply {
            timeInMillis = instantMs
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis
    }
}
