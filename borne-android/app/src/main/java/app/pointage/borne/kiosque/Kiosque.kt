package app.pointage.borne.kiosque

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import android.util.Log

/** Administrateur de l'appareil, requis pour le mode Device Owner. */
class AdminBorne : DeviceAdminReceiver()

/**
 * Mode kiosque (brief, « Kiosque et exploitation ») : l'application est installée en Device Owner
 *   adb shell dpm set-device-owner app.pointage.borne/.kiosque.AdminBorne
 * puis se verrouille seule à l'écran (Lock Task), remplace l'écran d'accueil et bloque la barre d'état.
 * Sans Device Owner (téléphone de test, terminal qui le refuse), seul le plein écran est appliqué.
 */
object Kiosque {
    private const val TAG = "Kiosque"

    private val RESTRICTIONS = listOf(
        UserManager.DISALLOW_SAFE_BOOT,              // le mode sans échec contournerait le kiosque
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,   // carte SD / clé USB
        UserManager.DISALLOW_USB_FILE_TRANSFER,      // pas de copie des données par câble
    )

    private fun dpm(c: Context) = c.getSystemService(DevicePolicyManager::class.java)
    private fun admin(c: Context) = ComponentName(c, AdminBorne::class.java)

    fun proprietaire(c: Context): Boolean = dpm(c).isDeviceOwnerApp(c.packageName)

    fun verrouille(c: Context): Boolean =
        c.getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    /** Politique de l'appareil, réappliquée à chaque démarrage (idempotente). Renvoie false sans Device Owner. */
    fun appliquerPolitique(c: Context): Boolean {
        if (!proprietaire(c)) return false
        val d = dpm(c); val a = admin(c)
        d.setLockTaskPackages(a, arrayOf(c.packageName))
        // La borne devient l'écran d'accueil : au démarrage et après « Accueil », on revient toujours sur elle.
        val accueil = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
        }
        accueil(c, true)
        d.addPersistentPreferredActivity(a, accueil, ComponentName(c.packageName, "${c.packageName}.Accueil"))
        d.setKeyguardDisabled(a, true)
        d.setStatusBarDisabled(a, true)
        RESTRICTIONS.forEach { d.addUserRestriction(a, it) }
        val secteur = BatteryManager.BATTERY_PLUGGED_AC or BatteryManager.BATTERY_PLUGGED_USB or
            BatteryManager.BATTERY_PLUGGED_WIRELESS
        reglage(c, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, secteur.toString())
        // Heure réseau : le serveur refuse un pointage daté de plus de 10 min dans le futur.
        reglage(c, Settings.Global.AUTO_TIME, "1")
        if (Build.VERSION.SDK_INT >= 28) d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        return true
    }

    /** À l'affichage de l'écran de pointage : verrouillage si possible. */
    fun entrer(activite: Activity) {
        if (!proprietaire(activite) || verrouille(activite) || Veille.enMaintenance()) return
        runCatching { activite.startLockTask() }.onFailure { Log.w(TAG, "Verrouillage impossible : ${it.javaClass.simpleName}") }
    }

    /** Maintenance par un technicien : la borne se reverrouille au retour sur son écran. */
    fun sortir(activite: Activity) {
        Veille.maintenance()
        if (verrouille(activite)) runCatching { activite.stopLockTask() }
    }

    /** Brief, section 8 : après le provisionnement, plus d'accès ADB. Les mises à jour passent par le serveur. */
    fun desactiverAdb(c: Context): Boolean {
        if (!proprietaire(c)) return false
        if (Build.VERSION.SDK_INT >= 30) dpm(c).addUserRestriction(admin(c), UserManager.DISALLOW_DEBUGGING_FEATURES)
        else reglage(c, Settings.Global.ADB_ENABLED, "0")
        return true
    }

    /** Retrait de la borne : levée de toutes les restrictions, puis abandon du rôle Device Owner. */
    fun retirer(c: Context) {
        if (!proprietaire(c)) return
        val d = dpm(c); val a = admin(c)
        runCatching {
            d.clearPackagePersistentPreferredActivities(a, c.packageName)
            d.setStatusBarDisabled(a, false)
            d.setKeyguardDisabled(a, false)
            (RESTRICTIONS + UserManager.DISALLOW_DEBUGGING_FEATURES).forEach { d.clearUserRestriction(a, it) }
            d.setLockTaskPackages(a, emptyArray())
            accueil(c, false)
        }
        @Suppress("DEPRECATION")
        d.clearDeviceOwnerApp(c.packageName)
    }

    private fun accueil(c: Context, actif: Boolean) {
        c.packageManager.setComponentEnabledSetting(ComponentName(c.packageName, "${c.packageName}.Accueil"),
            if (actif) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
    }

    private fun reglage(c: Context, nom: String, valeur: String) {
        runCatching { dpm(c).setGlobalSetting(admin(c), nom, valeur) }
            .onFailure { Log.w(TAG, "Réglage $nom refusé : ${it.javaClass.simpleName}") }
    }
}
