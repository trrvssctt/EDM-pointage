package app.pointage.borne.reconnaissance

import android.content.Context
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfRect
import org.opencv.core.Rect
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.CascadeClassifier
import org.opencv.objdetect.FaceDetectorYN
import org.opencv.objdetect.FaceRecognizerSF
import java.io.File
import kotlin.math.sqrt

/** Ligne YuNet : x, y, w, h, 5 points de repère (x, y), score — 15 valeurs. */
class Visage(val brut: FloatArray) {
    val x get() = brut[0]
    val y get() = brut[1]
    val largeur get() = brut[2]
    val hauteur get() = brut[3]
    val score get() = brut[14]
}

/**
 * Détection YuNet + signature SFace, équivalent Kotlin de MoteurFacial (common/moteur_facial.py).
 * Les images reçues sont en BGR 8 bits (comme cv2.VideoCapture), à l'endroit.
 * Une instance n'est pas réentrante : l'appeler depuis un seul fil d'analyse.
 */
class MoteurFacial(dossierModeles: File) {
    private val detecteur: FaceDetectorYN
    private val reconnaisseur: FaceRecognizerSF
    private var tailleCourante = Size(0.0, 0.0)

    init {
        val detection = File(dossierModeles, Parametres.MODELE_DETECTION)
        val reconnaissance = File(dossierModeles, Parametres.MODELE_RECONNAISSANCE)
        detecteur = FaceDetectorYN.create(
            detection.absolutePath, "",
            Size(Parametres.YUNET_TAILLE_INITIALE.toDouble(), Parametres.YUNET_TAILLE_INITIALE.toDouble()),
            Parametres.YUNET_SEUIL_SCORE, Parametres.YUNET_SEUIL_NMS, Parametres.YUNET_TOP_K,
        )
        reconnaisseur = FaceRecognizerSF.create(reconnaissance.absolutePath, "")
    }

    fun detecter(image: Mat): List<Visage> {
        if (image.cols() < 64 || image.rows() < 64) return emptyList()
        val taille = image.size()
        if (taille != tailleCourante) {
            detecteur.inputSize = taille
            tailleCourante = taille
        }
        val sortie = Mat()
        try {
            detecteur.detect(image, sortie)
            if (sortie.empty()) return emptyList()
            return (0 until sortie.rows()).map { i ->
                FloatArray(15).also { sortie.get(i, 0, it) }.let(::Visage)
            }
        } finally {
            sortie.release()
        }
    }

    /** Le plus grand visage de l'image, comme visage_principal() côté Python. */
    fun visagePrincipal(image: Mat): Visage? = detecter(image).maxByOrNull { it.largeur }

    /** Signature normalisée (128 valeurs) : alignCrop puis feature, puis division par la norme. */
    fun gabarit(image: Mat, visage: Visage): FloatArray {
        val ligne = Mat(1, 15, CvType.CV_32F).apply { put(0, 0, visage.brut) }
        val aligne = Mat()
        val caracteristique = Mat()
        try {
            reconnaisseur.alignCrop(image, ligne, aligne)
            reconnaisseur.feature(aligne, caracteristique)
            val v = FloatArray(Parametres.DIMENSION)
            caracteristique.get(0, 0, v) // sortie 1 × 128, CV_32F
            var norme = 0f
            for (x in v) norme += x * x
            norme = sqrt(norme)
            for (i in v.indices) v[i] /= norme
            return v
        } finally {
            ligne.release(); aligne.release(); caracteristique.release()
        }
    }

    companion object {
        /** Copie les modèles des assets vers le stockage privé (OpenCV les lit par chemin de fichier). */
        fun preparerModeles(contexte: Context): File {
            val dossier = File(contexte.noBackupFilesDir, "modeles").apply { mkdirs() }
            for (nom in listOf(Parametres.MODELE_DETECTION, Parametres.MODELE_RECONNAISSANCE, Parametres.CASCADE_YEUX)) {
                val cible = File(dossier, nom)
                // Taille connue seulement pour un asset non compressé (.onnx) ; la cascade .xml est compressée :
                // on la recopie si l'application a été installée ou mise à jour depuis la dernière copie.
                val taille = runCatching { contexte.assets.openFd("modeles/$nom").use { it.length } }.getOrNull()
                val aJour = if (taille != null) cible.length() == taille
                else cible.exists() && cible.lastModified() >= installation(contexte)
                if (aJour) continue
                val temporaire = File(dossier, "$nom.tmp")
                contexte.assets.open("modeles/$nom").use { entree ->
                    temporaire.outputStream().use { entree.copyTo(it) }
                }
                temporaire.renameTo(cible)
            }
            return dossier
        }

        private fun installation(contexte: Context): Long =
            contexte.packageManager.getPackageInfo(contexte.packageName, 0).lastUpdateTime
    }
}

/**
 * Mesures sur l'image infrarouge : visages détectés (YuNet, sur l'image IR convertie en 3 canaux)
 * et contraste de la zone où le visage RGB est attendu.
 */
class AnalyseurIR(private val moteur: MoteurFacial) {
    fun mesurer(ir: Mat, attendue: Boite): MesureIR {
        val bgr = Mat()
        try {
            when (ir.channels()) {
                1 -> Imgproc.cvtColor(ir, bgr, Imgproc.COLOR_GRAY2BGR)
                4 -> Imgproc.cvtColor(ir, bgr, Imgproc.COLOR_RGBA2BGR)
                else -> ir.copyTo(bgr)
            }
            val visages = moteur.detecter(bgr).map { Boite.de(it, bgr.cols(), bgr.rows()) }
            return MesureIR(visages, contraste(bgr, attendue))
        } finally {
            bgr.release()
        }
    }

    private fun contraste(bgr: Mat, b: Boite): Float? {
        val x = (b.x * bgr.cols()).toInt().coerceIn(0, bgr.cols() - 1)
        val y = (b.y * bgr.rows()).toInt().coerceIn(0, bgr.rows() - 1)
        val l = (b.l * bgr.cols()).toInt().coerceAtMost(bgr.cols() - x)
        val h = (b.h * bgr.rows()).toInt().coerceAtMost(bgr.rows() - y)
        if (l < 8 || h < 8) return null
        val zone = bgr.submat(Rect(x, y, l, h))
        val gris = Mat()
        val moyenne = MatOfDouble(); val ecart = MatOfDouble()
        try {
            Imgproc.cvtColor(zone, gris, Imgproc.COLOR_BGR2GRAY)
            Core.meanStdDev(gris, moyenne, ecart)
            return ecart.toArray()[0].toFloat()
        } finally {
            zone.release(); gris.release(); moyenne.release(); ecart.release()
        }
    }
}

/** Détecteur d'yeux ouverts (Haar), comme yeux_ouverts() de common/vivacite.py, pour le défi de clignement. */
class DetecteurYeux(fichierCascade: java.io.File) {
    private val cascade = CascadeClassifier(fichierCascade.absolutePath)

    /** Cascade illisible : 0 œil, donc le défi de clignement n'est jamais proposé (rotation à la place). */
    val disponible get() = !cascade.empty()

    fun yeuxOuverts(image: Mat, v: Visage): Int {
        if (!disponible) return 0
        val x = v.x.toInt().coerceAtLeast(0); val y = v.y.toInt().coerceAtLeast(0)
        val l = minOf(v.largeur.toInt(), image.cols() - x); val h = minOf((v.hauteur * 0.6f).toInt(), image.rows() - y)
        if (l <= 0 || h <= 0) return 0
        val zone = image.submat(Rect(x, y, l, h))
        val gris = Mat()
        val yeux = MatOfRect()
        try {
            Imgproc.cvtColor(zone, gris, Imgproc.COLOR_BGR2GRAY)
            Imgproc.equalizeHist(gris, gris)
            val min = maxOf(8.0, (v.largeur / 10).toDouble())
            cascade.detectMultiScale(gris, yeux, 1.1, 4, 0, Size(min, min), Size())
            return yeux.rows()
        } finally {
            zone.release(); gris.release(); yeux.release()
        }
    }
}
