package app.pointage.borne.camera

import android.content.Context
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.pointage.borne.reconnaissance.Parametres
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Caméra RGB via CameraX : un aperçu pour l'écran et une analyse en 640 × 480
 * (STRATEGY_KEEP_ONLY_LATEST : on ne traite que l'image la plus récente, sans file d'attente).
 * Un seul pipeline actif, pour tenir dans les 2 Go de RAM du terminal.
 */
class SourceCameraX(
    private val contexte: Context,
    private val proprietaire: LifecycleOwner,
    private val apercu: Preview.SurfaceProvider,
) : SourceImages {
    private val executeur: ExecutorService = Executors.newSingleThreadExecutor()
    private var fournisseur: ProcessCameraProvider? = null

    override fun demarrer(consommateur: (Trame) -> Unit) {
        val futur = ProcessCameraProvider.getInstance(contexte)
        futur.addListener({
            val f = futur.get().also { fournisseur = it }
            val resolution = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(
                    Size(Parametres.LARGEUR_ANALYSE, Parametres.HAUTEUR_ANALYSE),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            val preview = Preview.Builder().setResolutionSelector(resolution).build()
                .also { it.surfaceProvider = apercu }
            val analyse = ImageAnalysis.Builder()
                .setResolutionSelector(resolution)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analyse.setAnalyzer(executeur) { image ->
                val bgr = versBgr(image)
                try {
                    consommateur(Trame(bgr, null, image.imageInfo.timestamp))
                } catch (e: Exception) {
                    Log.e(TAG, "Analyse interrompue", e)
                } finally {
                    bgr.release()
                    image.close()
                }
            }
            f.unbindAll()
            f.bindToLifecycle(proprietaire, choisirCamera(f), preview, analyse)
        }, ContextCompat.getMainExecutor(contexte))
    }

    override fun arreter() {
        fournisseur?.unbindAll()
        executeur.shutdown()
    }

    /**
     * Caméra avant si elle existe, sinon arrière, sinon la première disponible.
     * Sur le TR08AC, l'identifiant de la caméra RGB sera confirmé par l'outil de diagnostic.
     */
    private fun choisirCamera(f: ProcessCameraProvider): CameraSelector = when {
        f.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
        f.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
        else -> f.availableCameraInfos.first().cameraSelector
    }

    companion object {
        private const val TAG = "Camera"

        /** RGBA (avec éventuel bourrage de ligne) → BGR à l'endroit, comme cv2.VideoCapture. */
        fun versBgr(image: ImageProxy): Mat {
            val plan = image.planes[0]
            val rgba = Mat(image.height, image.width, CvType.CV_8UC4, plan.buffer, plan.rowStride.toLong())
            val bgr = Mat()
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            rgba.release()
            val code = when (image.imageInfo.rotationDegrees) {
                90 -> Core.ROTATE_90_CLOCKWISE
                180 -> Core.ROTATE_180
                270 -> Core.ROTATE_90_COUNTERCLOCKWISE
                else -> return bgr
            }
            val droite = Mat()
            Core.rotate(bgr, droite, code)
            bgr.release()
            return droite
        }
    }
}
