package app.pointage.borne

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.pointage.borne.kiosque.Kiosque
import app.pointage.borne.kiosque.Veille
import app.pointage.borne.ui.ActionsAppareil
import app.pointage.borne.ui.MenuTechnicien
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.pointage.borne.camera.SourceCameraX
import app.pointage.borne.camera.SourceImageFixe
import app.pointage.borne.camera.SourceImages
import app.pointage.borne.ui.BorneViewModel
import app.pointage.borne.ui.EcranBorne
import app.pointage.borne.ui.EcranPermission
import app.pointage.borne.ui.EcranProvisionnement
import java.io.File

class MainActivity : ComponentActivity() {
    private val modele: BorneViewModel by viewModels()
    private val autorise = mutableStateOf(false)
    private var source: SourceImages? = null
    private lateinit var previewView: PreviewView

    private val demandePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        autorise.value = it
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pleinEcran()
        // Borne en libre accès : le bouton Retour ne quitte pas l'écran de pointage.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = Unit })
        previewView = PreviewView(this).apply {
            // TextureView : plus fiable que SurfaceView sur les HAL caméra anciennes (LEGACY).
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        autorise.value = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (!autorise.value) demandePermission.launch(Manifest.permission.CAMERA)

        setContent {
            val etat by modele.etat.collectAsStateWithLifecycle()
            val permission by autorise
            when {
                !permission -> EcranPermission { demandePermission.launch(Manifest.permission.CAMERA) }
                !etat.configuree -> EcranProvisionnement(etat, modele::configurer)
                else -> {
                    if (source == null) demarrerCamera()
                    LaunchedEffect(Unit) { Kiosque.entrer(this@MainActivity) } // juste après le provisionnement
                    var technicien by remember { mutableStateOf(false) }
                    EcranBorne(etat, previewView, modele::reinitialiser, { modele.choisirMode(it) }, { modele.annuler() },
                        surTechnicien = { technicien = true })
                    if (technicien) MenuTechnicien(modele, ActionsAppareil(::ouvrirParametres)) { technicien = false }
                }
            }
        }
    }

    override fun onPause() {
        Veille.auPremierPlan = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        Veille.auPremierPlan = true
        pleinEcran()
        // Verrouillage seulement une fois la borne configurée : le provisionnement peut demander le clavier, le réseau…
        if (modele.etat.value.configuree) Kiosque.entrer(this)
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) pleinEcran()
    }

    private fun pleinEcran() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Maintenance : sortie du verrouillage le temps des réglages (10 min au plus). « Accueil » ramène sur la borne,
     * qui se reverrouille ; sinon la veille la ramène à la fin du délai.
     */
    private fun ouvrirParametres() {
        Kiosque.sortir(this)
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            Veille.finMaintenance()
            if (modele.etat.value.configuree) Kiosque.entrer(this)
        }
    }

    private fun demarrerCamera() {
        // Développement : une image déposée par ADB remplace la caméra (aucun effet en version distribuée).
        val imageTest = getExternalFilesDir(null)?.let { File(it, "image_test.jpg") }
        source = if (BuildConfig.DEBUG && imageTest?.exists() == true) SourceImageFixe(imageTest)
        else SourceCameraX(this, this, previewView.surfaceProvider)
        source?.demarrer(modele::analyser)
    }

    override fun onDestroy() {
        source?.arreter()
        super.onDestroy()
    }
}
