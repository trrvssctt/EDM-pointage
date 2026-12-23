package app.pointage.borne.kiosque

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import app.pointage.borne.BuildConfig
import app.pointage.borne.reseau.ApiMiseAJour
import app.pointage.borne.reseau.VersionDisponible
import java.io.File
import java.security.MessageDigest

enum class EtatMiseAJour { AUCUNE, A_JOUR, TELECHARGEE, INSTALLATION_LANCEE, REFUSEE, ERREUR }

/**
 * Contrôles d'un APK téléchargé, en Kotlin pur (testés sur la JVM). Android vérifie en plus, à l'installation,
 * que l'APK est signé par le même certificat que la borne installée : un APK étranger est refusé.
 */
object ControleApk {
    const val TAILLE_MAX = 200L * 1024 * 1024

    fun aInstaller(courant: Int, v: VersionDisponible?) = v != null && v.versionCode > courant

    /** null si l'APK est conforme à l'annonce du serveur ; sinon la raison du refus. */
    fun refus(annonce: VersionDisponible, taille: Long, sha256: String, paquet: String?, versionCode: Int?,
              paquetAttendu: String): String? = when {
        taille != annonce.taille -> "taille"
        !MessageDigest.isEqual(sha256.lowercase().toByteArray(), annonce.sha256.lowercase().toByteArray()) -> "empreinte"
        paquet != null && paquet != paquetAttendu -> "paquet"
        versionCode != null && versionCode != annonce.versionCode -> "version"
        else -> null
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { e -> val t = ByteArray(64 * 1024); while (true) { val n = e.read(t); if (n < 0) break; md.update(t, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Mise à jour de l'APK sans action du client (brief, « Kiosque et exploitation ») : le serveur annonce une version,
 * la borne la télécharge, vérifie taille et empreinte SHA-256, puis l'installe quand personne ne pointe.
 * En Device Owner l'installation est silencieuse ; sinon Android demanderait une confirmation, que la borne ne
 * présente pas (installation à faire par un technicien). L'application redémarre seule (MY_PACKAGE_REPLACED).
 */
class MiseAJour(
    private val contexte: Context,
    private val api: () -> ApiMiseAJour?,
    private val inactive: () -> Boolean,
    private val journal: (String) -> Unit,
) {
    private val dossier = File(contexte.noBackupFilesDir, "mise-a-jour")
    private val fichier = File(dossier, "borne.apk")

    /** Fichiers d'une mise à jour précédente (installée ou abandonnée). */
    fun nettoyer() { dossier.deleteRecursively() }

    @Synchronized
    fun verifier(immediat: Boolean = false): EtatMiseAJour {
        val client = api() ?: return EtatMiseAJour.AUCUNE
        val annonce = runCatching { client.versionDisponible() }
            .getOrElse { journal("Mise à jour : ${it.javaClass.simpleName}"); return EtatMiseAJour.ERREUR }
            ?: return EtatMiseAJour.AUCUNE
        if (!ControleApk.aInstaller(BuildConfig.VERSION_CODE, annonce)) return EtatMiseAJour.A_JOUR
        if (annonce.taille > ControleApk.TAILLE_MAX) return refuser("taille")

        dossier.mkdirs()
        val dejaLa = fichier.length() == annonce.taille && ControleApk.sha256(fichier) == annonce.sha256
        if (!dejaLa) runCatching { client.telechargerApk(fichier, annonce.taille) }
            .onFailure { journal("Téléchargement : ${it.javaClass.simpleName}"); nettoyer(); return EtatMiseAJour.ERREUR }

        val info = infosArchive()
        ControleApk.refus(annonce, fichier.length(), ControleApk.sha256(fichier), info?.packageName,
            info?.let { @Suppress("DEPRECATION") it.versionCode }, contexte.packageName)?.let { return refuser(it) }

        if (!immediat && !inactive()) return EtatMiseAJour.TELECHARGEE // nouvel essai au prochain cycle
        return runCatching { installer(); EtatMiseAJour.INSTALLATION_LANCEE }
            .getOrElse { journal("Installation : ${it.javaClass.simpleName}"); EtatMiseAJour.ERREUR }
    }

    private fun refuser(raison: String): EtatMiseAJour {
        journal("Mise à jour refusée : $raison")
        nettoyer()
        return EtatMiseAJour.REFUSEE
    }

    private fun infosArchive(): PackageInfo? =
        contexte.packageManager.getPackageArchiveInfo(fichier.absolutePath, 0)

    private fun installer() {
        val installateur = contexte.packageManager.packageInstaller
        val parametres = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(contexte.packageName) }
        if (Build.VERSION.SDK_INT >= 31) parametres.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installateur.createSession(parametres)
        installateur.openSession(id).use { session ->
            fichier.inputStream().use { entree ->
                session.openWrite("borne.apk", 0, fichier.length()).use { sortie ->
                    entree.copyTo(sortie); session.fsync(sortie)
                }
            }
            val retour = PendingIntent.getBroadcast(contexte, id, Intent(contexte, ResultatInstallation::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            journal("Installation de la mise à jour")
            session.commit(retour.intentSender)
        }
    }
}

/** Résultat de l'installation (l'application est remplacée en cas de succès). */
class ResultatInstallation : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (val statut = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Log.i("MiseAJour", "Mise à jour installée")
            // Sans Device Owner : pas de fenêtre de confirmation sur une borne en libre accès.
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Log.w("MiseAJour", "Installation manuelle requise (pas Device Owner)")
            else -> Log.w("MiseAJour", "Installation échouée, statut $statut")
        }
    }
}

