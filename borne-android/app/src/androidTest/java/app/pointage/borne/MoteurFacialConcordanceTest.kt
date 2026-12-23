package app.pointage.borne

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pointage.borne.reconnaissance.Galerie
import app.pointage.borne.reconnaissance.MoteurFacial
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.OpenCVLoader
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs

/**
 * Vérifie que la borne calcule la même signature que le serveur pour la même image :
 * condition pour que les agents enrôlés côté serveur soient reconnus sur la borne.
 * Référence produite par outils/generer_reference.py (moteur Python).
 */
@RunWith(AndroidJUnit4::class)
class MoteurFacialConcordanceTest {
    @Test
    fun memeSignatureQueLeServeur() {
        assertTrue(OpenCVLoader.initLocal())
        val tests = InstrumentationRegistry.getInstrumentation().context
        val cible = InstrumentationRegistry.getInstrumentation().targetContext
        val reference = JSONObject(tests.assets.open("reference_visage_test.json").bufferedReader().readText())

        val octets = tests.assets.open("visage_test.jpg").readBytes()
        val image = Imgcodecs.imdecode(MatOfByte(*octets), Imgcodecs.IMREAD_COLOR)
        assertEquals(reference.getJSONArray("image").getInt(0), image.cols())

        val moteur = MoteurFacial(MoteurFacial.preparerModeles(cible))
        val visage = moteur.visagePrincipal(image)
        assertNotNull("Aucun visage détecté", visage)

        val boiteRef = reference.getJSONArray("visage")
        for (i in 0 until 4) assertEquals("Boîte YuNet, valeur $i", boiteRef.getDouble(i), visage!!.brut[i].toDouble(), 1.0)

        val signature = moteur.gabarit(image, visage!!)
        val attendue = Galerie.base64VersVecteur(reference.getString("gabarit"))
        val similarite = Galerie.produitScalaire(signature, attendue)
        android.util.Log.i("Concordance", "Similarité avec le serveur : $similarite (OpenCV serveur ${reference.getString("opencv")})")
        assertTrue("Similarité $similarite trop faible", similarite > 0.99f)
    }
}
