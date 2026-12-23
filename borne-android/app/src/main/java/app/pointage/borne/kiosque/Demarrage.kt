package app.pointage.borne.kiosque

import android.app.ActivityOptions
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import app.pointage.borne.MainActivity

/** Démarrage automatique au boot (BOOT_COMPLETED) et après une mise à jour de l'APK (MY_PACKAGE_REPLACED). */
class DemarrageBorne : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Kiosque.appliquerPolitique(c)
                Veille.programmer(c)
                lancer(c)
            }
            Veille.ACTION -> if (Veille.doitRamener(c)) lancer(c)
        }
    }

    private fun lancer(c: Context) {
        runCatching { c.startActivity(ouvrir(c)) }
            .onFailure { Log.w("Kiosque", "Ouverture refusée : ${it.javaClass.simpleName}") }
    }
}

/**
 * Veille (Device Owner seulement) : chaque minute, ramène l'écran de pointage s'il n'est plus au premier plan,
 * par exemple après l'arrêt du processus par le système. Suspendue pendant une maintenance du technicien.
 */
object Veille {
    const val ACTION = "app.pointage.borne.VEILLE"
    private const val MAINTENANCE_MS = 10 * 60_000L

    @Volatile var auPremierPlan = false
    @Volatile private var maintenanceJusqua = 0L

    fun maintenance() { maintenanceJusqua = SystemClock.elapsedRealtime() + MAINTENANCE_MS }
    fun finMaintenance() { maintenanceJusqua = 0 }
    fun enMaintenance() = SystemClock.elapsedRealtime() < maintenanceJusqua

    fun doitRamener(c: Context) = Kiosque.proprietaire(c) && !auPremierPlan && !enMaintenance()

    fun programmer(c: Context) {
        if (!Kiosque.proprietaire(c)) return
        val pi = PendingIntent.getBroadcast(c, 1, Intent(c, DemarrageBorne::class.java).setAction(ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(AlarmManager::class.java).setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + 60_000, 60_000, pi)
    }
}

/**
 * Android 14+ : une alarme ne peut ouvrir l'écran que si l'application l'autorise à la création
 * (sans effet sur Android 7.1 du TR08AC, sans cette restriction). La borne y a droit en Device Owner.
 */
fun autoriserOuverture(): Bundle? = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic()
    .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    .toBundle() else null

fun ouvrir(c: Context): Intent = Intent(c, MainActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

/**
 * Relance après un arrêt inattendu : l'écran de pointage ne doit jamais rester éteint.
 * Délai croissant si les arrêts se répètent (3 s, puis 30 s, puis 5 min), pour ne pas boucler.
 */
object Relance {
    private const val PREFS = "relance"

    fun installer(c: Context) {
        val precedent = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { fil, erreur ->
            // Type seulement : le message pourrait contenir des données (brief, section 8).
            Log.e("Borne", "Arrêt inattendu : ${erreur.javaClass.name}")
            runCatching { programmer(c, delaiApresArret(c, System.currentTimeMillis())) }
            precedent?.uncaughtException(fil, erreur)
        }
    }

    /** Délai avant relance selon le nombre d'arrêts des 10 dernières minutes (mémorisé sur disque). */
    fun delaiApresArret(c: Context, maintenant: Long): Long {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val recents = (p.getString("arrets", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }
            .filter { maintenant - it < 10 * 60_000 } + maintenant
        p.edit().putString("arrets", recents.joinToString(",")).commit()
        return delai(recents.size)
    }

    fun delai(arretsRecents: Int): Long = when {
        arretsRecents <= 2 -> 3_000
        arretsRecents <= 4 -> 30_000
        else -> 5 * 60_000
    }

    private fun programmer(c: Context, delaiMs: Long) {
        val pi = PendingIntent.getActivity(c, 0, ouvrir(c), PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            autoriserOuverture())
        c.getSystemService(AlarmManager::class.java)
            .set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delaiMs, pi)
    }
}
