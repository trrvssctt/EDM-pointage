package app.pointage.borne.reconnaissance

/**
 * Paramètres de reconnaissance, recopiés à l'identique du moteur Python
 * (common/moteur_facial.py et terminal/service.py). Toute modification côté serveur
 * doit être reportée ici, sinon les signatures de la borne ne seront plus comparables.
 */
object Parametres {
    const val MODELE_DETECTION = "face_detection_yunet_2023mar.onnx"
    const val MODELE_RECONNAISSANCE = "face_recognition_sface_2021dec.onnx"
    /** Détecteur d'yeux de Haar fourni avec OpenCV (cv2.data.haarcascades), pour le défi de clignement. */
    const val CASCADE_YEUX = "haarcascade_eye_tree_eyeglasses.xml"

    // FaceDetectorYN.create(..., (320, 320), 0.7, 0.3, 5000)
    const val YUNET_TAILLE_INITIALE = 320
    const val YUNET_SEUIL_SCORE = 0.7f
    const val YUNET_SEUIL_NMS = 0.3f
    const val YUNET_TOP_K = 5000

    /** Taille des images analysées : la borne Python capture en 640 × 480. */
    const val LARGEUR_ANALYSE = 640
    const val HAUTEUR_ANALYSE = 480

    const val DIMENSION = 128
    const val SEUIL_SIMILARITE = 0.42f      // EDM_SEUIL_SIMILARITE
    const val SCORE_MIN_DETECTION = 0.85f
    const val TAILLE_MIN_POINTAGE = 90      // largeur minimale du visage (px)
    const val IMAGES_STABLES = 8            // « Restez immobile une seconde »
}
