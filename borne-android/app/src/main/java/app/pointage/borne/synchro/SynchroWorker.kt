package app.pointage.borne.synchro

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.pointage.borne.BorneApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Filet de sécurité de la synchronisation : la boucle de l'application envoie toutes les 10 s,
 * mais si le processus est tué ou le réseau coupé, WorkManager relance l'envoi dès que le réseau
 * revient, y compris après un redémarrage du terminal. Les renvois sont sans risque (idempotence par UUID).
 */
class SynchroWorker(contexte: Context, parametres: WorkerParameters) : CoroutineWorker(contexte, parametres) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val conteneur = (applicationContext as BorneApplication).conteneur
        if (!conteneur.demarrer()) return@withContext Result.success() // terminal pas encore provisionné
        val synchro = conteneur.synchro ?: return@withContext Result.success()
        val enLigne = synchro.cycle()
        if (!enLigne && conteneur.stockage.nbEnAttente() > 0) Result.retry() else Result.success()
    }

    companion object {
        private const val ENVOI = "synchro-envoi"
        private const val PERIODIQUE = "synchro-periodique"
        private val reseau = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun programmerEnvoi(contexte: Context) {
            val requete = OneTimeWorkRequestBuilder<SynchroWorker>()
                .setConstraints(reseau)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(contexte).enqueueUniqueWork(ENVOI, ExistingWorkPolicy.KEEP, requete)
        }

        fun programmerPeriodique(contexte: Context) {
            val requete = PeriodicWorkRequestBuilder<SynchroWorker>(15, TimeUnit.MINUTES).setConstraints(reseau).build()
            WorkManager.getInstance(contexte)
                .enqueueUniquePeriodicWork(PERIODIQUE, ExistingPeriodicWorkPolicy.KEEP, requete)
        }

        fun annuler(contexte: Context) {
            WorkManager.getInstance(contexte).apply { cancelUniqueWork(ENVOI); cancelUniqueWork(PERIODIQUE) }
        }
    }
}
