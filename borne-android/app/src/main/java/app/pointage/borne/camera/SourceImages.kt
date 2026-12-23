package app.pointage.borne.camera

import org.opencv.core.Mat

/**
 * Images synchronisées remises à l'analyse. [rgb] est en BGR (convention OpenCV), à l'endroit.
 * [ir] restera null tant que la caméra infrarouge du TR08AC n'est pas identifiée
 * (second cameraId, caméra UVC ou SDK du fabricant : voir l'étape 1 du brief).
 * Le consommateur ne doit pas conserver les Mat : la source les libère après l'appel.
 */
class Trame(val rgb: Mat, val ir: Mat?, val horodatageNs: Long)

interface SourceImages {
    fun demarrer(consommateur: (Trame) -> Unit)
    fun arreter()
}
