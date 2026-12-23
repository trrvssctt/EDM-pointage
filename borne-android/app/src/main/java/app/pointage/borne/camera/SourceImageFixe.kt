package app.pointage.borne.camera

import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import kotlin.concurrent.thread

/**
 * Développement uniquement : rejoue une image à la place de la caméra, comme `--camera video.mp4`
 * de la borne Python. Sert à tester le parcours complet sur émulateur, qui n'a pas de visage à filmer.
 * Activée par MainActivity seulement dans la version debug, si le fichier existe.
 */
class SourceImageFixe(private val fichier: File, private val intervalleMs: Long = 100) : SourceImages {
    @Volatile private var actif = false

    override fun demarrer(consommateur: (Trame) -> Unit) {
        actif = true
        thread(name = "image-fixe", isDaemon = true) {
            OpenCVLoader.initLocal() // la bibliothèque native peut ne pas être encore chargée
            val image: Mat = Imgcodecs.imread(fichier.absolutePath)
            if (image.empty()) {
                Log.e(TAG, "Image illisible : ${fichier.name}")
                return@thread
            }
            while (actif) {
                runCatching { consommateur(Trame(image, null, System.nanoTime())) }
                    .onFailure { Log.e(TAG, "Analyse interrompue", it) }
                Thread.sleep(intervalleMs)
            }
            image.release()
        }
    }

    override fun arreter() {
        actif = false
    }

    private companion object {
        const val TAG = "ImageFixe"
    }
}
