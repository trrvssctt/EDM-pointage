package app.pointage.borne.kiosque

import app.pointage.borne.reseau.VersionDisponible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MiseAJourTest {
    private val annonce = VersionDisponible(6, "0.6.0", "ab".repeat(32), 1234)

    @Test
    fun seuleUneVersionPlusRecenteEstInstallee() {
        assertTrue(ControleApk.aInstaller(5, annonce))
        assertFalse(ControleApk.aInstaller(6, annonce))
        assertFalse(ControleApk.aInstaller(7, annonce))   // pas de retour en arrière
        assertFalse(ControleApk.aInstaller(5, null))
    }

    @Test
    fun apkConformeALAnnonce() {
        val p = "app.pointage.borne"
        assertNull(ControleApk.refus(annonce, 1234, "AB".repeat(32), p, 6, p))
        assertNull(ControleApk.refus(annonce, 1234, "ab".repeat(32), null, null, p)) // infos d'archive illisibles
        assertEquals("taille", ControleApk.refus(annonce, 1235, "ab".repeat(32), p, 6, p))
        assertEquals("empreinte", ControleApk.refus(annonce, 1234, "cd".repeat(32), p, 6, p))
        assertEquals("paquet", ControleApk.refus(annonce, 1234, "ab".repeat(32), "com.autre", 6, p))
        assertEquals("version", ControleApk.refus(annonce, 1234, "ab".repeat(32), p, 5, p))
    }

    @Test
    fun empreinteSha256() {
        val f = File.createTempFile("apk", ".bin").apply { writeText("abc"); deleteOnExit() }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ControleApk.sha256(f))
    }

    @Test
    fun relanceDeMoinsEnMoinsRapideSiLesArretsSeRepetent() {
        assertEquals(3_000L, Relance.delai(1))
        assertEquals(3_000L, Relance.delai(2))
        assertEquals(30_000L, Relance.delai(3))
        assertEquals(300_000L, Relance.delai(6))
    }
}
