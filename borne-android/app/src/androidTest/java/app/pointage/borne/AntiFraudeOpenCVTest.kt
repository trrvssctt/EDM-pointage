package app.pointage.borne

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pointage.borne.reconnaissance.AnalyseurIR
import app.pointage.borne.reconnaissance.Boite
import app.pointage.borne.reconnaissance.ControleIR
import app.pointage.borne.reconnaissance.DetecteurYeux
import app.pointage.borne.reconnaissance.MoteurFacial
import app.pointage.borne.reconnaissance.Parametres
import app.pointage.borne.reconnaissance.ParametresIR
import app.pointage.borne.reconnaissance.VerdictIR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

/**
 * Parties OpenCV de l'anti-fraude, sur l'appareil. Faute de vraie caméra IR, une image IR est simulée :
 * l'image de test en niveaux de gris (visage réel), une image noire (écran de téléphone, qui n'émet pas d'IR),
 * une image uniforme (surface plate), et une image décalée (caméras non calibrées).
 */
@RunWith(AndroidJUnit4::class)
class AntiFraudeOpenCVTest {
    companion object {
        lateinit var moteur: MoteurFacial
        lateinit var dossier: File
        lateinit var image: Mat

        @JvmStatic @BeforeClass
        fun charger() {
            assertTrue(OpenCVLoader.initLocal())
            val inst = InstrumentationRegistry.getInstrumentation()
            dossier = MoteurFacial.preparerModeles(inst.targetContext)
            moteur = MoteurFacial(dossier)
            val octets = inst.context.assets.open("visage_test.jpg").readBytes()
            image = Imgcodecs.imdecode(MatOfByte(*octets), Imgcodecs.IMREAD_COLOR)
        }
    }

    private val visage get() = moteur.visagePrincipal(image)!!
    private val boite get() = Boite.de(visage, image.cols(), image.rows())
    private fun gris() = Mat().also { Imgproc.cvtColor(image, it, Imgproc.COLOR_BGR2GRAY) }
    private fun verdict(ir: Mat, p: ParametresIR = ParametresIR()) =
        ControleIR.evaluer(boite, AnalyseurIR(moteur).mesurer(ir, ControleIR.recaler(boite, p)), p)

    @Test
    fun visageReelEnIRConforme() {
        val ir = gris()
        val mesure = AnalyseurIR(moteur).mesurer(ir, boite)
        assertTrue("Contraste ${mesure.contraste}", (mesure.contraste ?: 0f) >= ParametresIR().contrasteMin)
        assertEquals(VerdictIR.CONFORME, verdict(ir))
    }

    @Test
    fun ecranSansInfrarouge() {
        assertEquals(VerdictIR.SANS_VISAGE, verdict(Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1)))
    }

    @Test
    fun surfaceUniformeSansContraste() {
        val uniforme = Mat(image.rows(), image.cols(), CvType.CV_8UC1, Scalar(128.0))
        val mesure = AnalyseurIR(moteur).mesurer(uniforme, boite)
        assertTrue(mesure.visages.isEmpty())
        assertEquals(0f, mesure.contraste!!, 0.01f)
    }

    @Test
    fun decalageCorrigeParLaCalibration() {
        val dx = 0.15f
        val decale = Mat()
        val m = Mat(2, 3, CvType.CV_64F).apply { put(0, 0, 1.0, 0.0, (dx * image.cols()).toDouble(), 0.0, 1.0, 0.0) }
        Imgproc.warpAffine(gris(), decale, m, gris().size())
        assertEquals(VerdictIR.DECALE, verdict(decale))
        assertEquals(VerdictIR.CONFORME, verdict(decale, ParametresIR(decalageX = dx)))
    }

    @Test
    fun yeuxMemeResultatQueLeServeur() {
        val yeux = DetecteurYeux(File(dossier, Parametres.CASCADE_YEUX))
        assertTrue(yeux.disponible)
        assertEquals(0, yeux.yeuxOuverts(image, visage))   // common/vivacite.py donne aussi 0 sur cette image
    }

    /**
     * Parité sur une photo où les yeux sont visibles. Aucune photo de personne n'est versionnée : l'image est
     * poussée sur l'appareil pour le test, avec le résultat de yeux_ouverts() côté Python :
     *   -e image_yeux /data/local/tmp/yeux.jpg -e yeux_attendus 2
     */
    @Test
    fun yeuxOuvertsPuisFermes() {
        val args = InstrumentationRegistry.getArguments()
        val chemin = args.getString("image_yeux")
        assumeTrue("Image non fournie", chemin != null)
        val photo = Imgcodecs.imread(chemin!!)
        val v = moteur.visagePrincipal(photo)!!
        val yeux = DetecteurYeux(File(dossier, Parametres.CASCADE_YEUX))
        assertEquals(args.getString("yeux_attendus")!!.toInt(), yeux.yeuxOuverts(photo, v))
        // Haut du visage masqué (yeux « fermés ») : aucun œil.
        Imgproc.rectangle(photo, org.opencv.core.Rect(v.x.toInt(), v.y.toInt(), v.largeur.toInt(),
            (v.hauteur * 0.6f).toInt()), Scalar(90.0, 110.0, 140.0), -1)
        assertEquals(0, yeux.yeuxOuverts(photo, v))
    }

    @Test
    fun cascadeAbsenteNeBloquePas() {
        val absente = DetecteurYeux(File(dossier, "inexistant.xml"))
        assertEquals(0, absente.yeuxOuverts(image, visage))
    }
}
