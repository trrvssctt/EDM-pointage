package app.pointage.borne.reconnaissance

import kotlin.random.Random

/**
 * Défis de vivacité, d'après common/vivacite.py (anti-fraude photo / écran / vidéo).
 *
 * - Rotation de la tête : sur un visage réel (3D), le nez se déplace nettement par rapport aux yeux quand
 *   la tête tourne ; sur une photo ou un écran (plan), ce rapport reste constant.
 * - Clignement : les yeux détectés ouverts disparaissent brièvement puis réapparaissent.
 *
 * Le défi et la direction sont tirés au hasard (pas de vidéo préparée), et l'identité est revérifiée à la fin.
 * Kotlin pur : les yeux ouverts sont comptés par l'appelant (détecteur de Haar OpenCV).
 */
const val DROITE = "droite"
const val GAUCHE = "gauche"

/** Réglages des défis ; valeurs par défaut reprises du serveur, modifiables à distance (voir ParametresAntiFraude). */
data class ParametresVivacite(
    val ecartRequis: Float = 0.13f,       // ECART_REQUIS : déplacement relatif minimal du nez
    val imagesConsecutives: Int = 3,      // IMAGES_CONSECUTIVES : pose tenue sur 3 images
    val dureeMaxMs: Long = 10_000L,       // 7 s côté Python + temps du retour face à la caméra
    val retourFace: Boolean = true,       // revérification de l'identité sur un visage de face, plus fiable
    val amplitudePhoto: Float = 0.06f,    // AMPLITUDE_PHOTO : en dessous, visage rigide = photo ou écran
    val defis: Set<String> = setOf(DefiRotation.TYPE, DefiClignement.TYPE),
)

/** Position horizontale du nez entre les deux yeux (≈ 0,5 de face). */
fun rapportLacet(v: Visage): Float {
    val x0 = minOf(v.brut[4], v.brut[6]); val x1 = maxOf(v.brut[4], v.brut[6])
    val ecart = x1 - x0
    return if (ecart < 1f) 0.5f else (v.brut[8] - x0) / ecart
}

sealed interface Defi {
    val type: String
    val direction: String?
    val consigne: String
    val debutMs: Long
    val dureeMaxMs: Long
    /** Indication à l'écran : la tête tourne du mauvais côté. */
    val sensInverse: Boolean get() = false
    /** Variation du lacet pendant le défi (10e–90e centiles) : quasi nulle pour une photo ou un écran. */
    val amplitude: Float

    /** À appeler à chaque image où le visage est présent. Renvoie true quand le défi est réussi. */
    fun mettreAJour(visage: Visage, yeuxOuverts: () -> Int): Boolean
    fun expire(maintenantMs: Long): Boolean
    fun restantMs(maintenantMs: Long) = (dureeMaxMs - (maintenantMs - debutMs)).coerceAtLeast(0)
}

private class SuiviLacet(initial: Float) {
    private val valeurs = mutableListOf(initial)
    fun ajouter(l: Float) { valeurs += l }
    fun amplitude(): Float {
        val tri = valeurs.sorted()
        fun centile(p: Float): Float {           // interpolation linéaire, comme numpy.percentile
            val pos = p * (tri.size - 1); val i = pos.toInt(); val f = pos - i
            return if (i + 1 < tri.size) tri[i] + f * (tri[i + 1] - tri[i]) else tri[i]
        }
        return centile(0.9f) - centile(0.1f)
    }
}

/** Défi de rotation de la tête (DefiVivacite côté Python), avec retour face à la caméra. */
class DefiRotation(
    visageInitial: Visage,
    override val debutMs: Long,
    private val p: ParametresVivacite = ParametresVivacite(),
    cameraMiroir: Boolean = false,
    override val direction: String = if (Random.nextBoolean()) DROITE else GAUCHE,
) : Defi {
    override val type = TYPE
    override val dureeMaxMs get() = p.dureeMaxMs
    private val reference = rapportLacet(visageInitial)
    // Caméra non inversée : la droite de l'agent apparaît à gauche de l'image, donc tourner vers sa droite
    // fait diminuer le rapport. sens ramène la direction demandée à « le rapport augmente ».
    private val sens = (if (direction == DROITE) -1f else 1f) * (if (cameraMiroir) -1f else 1f)
    private var plancher = sens * reference
    private var sommet = plancher
    private var tenu = 0
    private val lacets = SuiviLacet(reference)
    var tourne = false; private set
    override var sensInverse = false; private set
    var reussi = false; private set

    override val consigne get() = if (tourne) "Revenez face à la caméra" else "Tournez lentement la tête vers la $direction"
    override val amplitude get() = lacets.amplitude()

    override fun expire(maintenantMs: Long) = !reussi && maintenantMs - debutMs > p.dureeMaxMs

    override fun mettreAJour(visage: Visage, yeuxOuverts: () -> Int): Boolean {
        if (reussi) return true
        val lacet = rapportLacet(visage)
        lacets.ajouter(lacet)
        val valeur = sens * lacet
        if (!tourne) {
            sensInverse = valeur <= sens * reference - p.ecartRequis
            // La progression part de la position la plus opposée : gauche et droite se confondent facilement.
            plancher = minOf(plancher, valeur)
            tenu = if (valeur - plancher >= p.ecartRequis) tenu + 1 else 0
            if (tenu >= p.imagesConsecutives) {
                tourne = true; sensInverse = false
                sommet = valeur
                reussi = !p.retourFace
            }
            return reussi
        }
        sommet = maxOf(sommet, valeur)
        if (sommet - valeur >= p.ecartRequis * 0.7f) reussi = true // nettement revenu vers la caméra
        return reussi
    }

    companion object { const val TYPE = "tourner" }
}

/** Défi de clignement : ouverts → fermés (2 à 10 images) → ouverts. */
class DefiClignement(
    visageInitial: Visage,
    override val debutMs: Long,
    private val p: ParametresVivacite = ParametresVivacite(),
) : Defi {
    override val type = TYPE
    override val direction: String? = null
    override val consigne = "Clignez des yeux"
    override val dureeMaxMs get() = p.dureeMaxMs
    private var ouvertsVus = 0
    private var fermes = 0
    private val lacets = SuiviLacet(rapportLacet(visageInitial))
    var reussi = false; private set
    override val amplitude get() = lacets.amplitude()

    override fun expire(maintenantMs: Long) = !reussi && maintenantMs - debutMs > p.dureeMaxMs

    override fun mettreAJour(visage: Visage, yeuxOuverts: () -> Int): Boolean {
        if (reussi) return true
        lacets.ajouter(rapportLacet(visage))
        if (yeuxOuverts() > 0) {
            if (ouvertsVus >= 2 && fermes in 2..10) reussi = true // au moins 2 images : un vrai clignement
            ouvertsVus++
            fermes = 0
        } else if (ouvertsVus >= 2) {
            fermes++
            if (fermes > 10) { ouvertsVus = 0; fermes = 0 } // yeux fermés trop longtemps : on recommence
        }
        return reussi
    }

    companion object { const val TYPE = "cligner" }
}

/** Tire un défi au hasard ; le clignement n'est proposé que si les yeux sont détectables (choisir_defi). */
fun choisirDefi(visage: Visage, yeuxOuverts: () -> Int, maintenantMs: Long, p: ParametresVivacite,
                cameraMiroir: Boolean = false, aleatoire: Random = Random.Default): Defi {
    val types = p.defis.ifEmpty { setOf(DefiRotation.TYPE) }.toList()
    val choix = types[aleatoire.nextInt(types.size)]
    if (choix == DefiClignement.TYPE && yeuxOuverts() > 0) return DefiClignement(visage, maintenantMs, p)
    return DefiRotation(visage, maintenantMs, p, cameraMiroir, if (aleatoire.nextBoolean()) DROITE else GAUCHE)
}
