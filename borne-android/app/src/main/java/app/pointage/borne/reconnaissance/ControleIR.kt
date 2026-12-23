package app.pointage.borne.reconnaissance

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Contrôle infrarouge (brief, section 3 « Anti-fraude infrarouge ») : un visage n'est accepté que si
 * un visage cohérent apparaît au même endroit dans le flux IR, après calibration du décalage entre les caméras.
 * - Un écran de téléphone n'émet pas d'infrarouge : pas de visage exploitable en IR.
 * - Une photo imprimée paraît plate et uniforme en IR : contraste trop faible.
 *
 * Seuils réglables à distance (voir ParametresAntiFraude) ; valeurs par défaut prudentes, à ajuster
 * sur le vrai TR08AC pendant le diagnostic.
 */
data class ParametresIR(
    /** Contrôle effectué si un flux IR est disponible. */
    val actif: Boolean = true,
    /** Sans flux IR, refuser le pointage. Faux tant que la caméra IR du TR08AC n'est pas branchée. */
    val obligatoire: Boolean = false,
    /** Calibration : boîte IR attendue = boîte RGB × échelle + décalage (en proportion de l'image). */
    val decalageX: Float = 0f,
    val decalageY: Float = 0f,
    val echelle: Float = 1f,
    /** Recouvrement minimal (IoU) entre la boîte RGB recalée et le visage trouvé en IR. */
    val recouvrementMin: Float = 0.35f,
    /** Écart-type minimal des niveaux de gris dans la zone du visage en IR (0–255) : en dessous, surface plate. */
    val contrasteMin: Float = 12f,
    /** Images conformes requises pendant le défi de vivacité. */
    val imagesConformesMin: Int = 3,
)

/** Boîte en proportions de l'image (0–1), pour comparer deux caméras de résolutions différentes. */
data class Boite(val x: Float, val y: Float, val l: Float, val h: Float) {
    fun recouvrement(o: Boite): Float {
        val ix = max(0f, min(x + l, o.x + o.l) - max(x, o.x))
        val iy = max(0f, min(y + h, o.y + o.h) - max(y, o.y))
        val inter = ix * iy
        val union = l * h + o.l * o.h - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        fun de(v: Visage, largeurImage: Int, hauteurImage: Int) =
            Boite(v.x / largeurImage, v.y / hauteurImage, v.largeur / largeurImage, v.hauteur / hauteurImage)
    }
}

enum class VerdictIR { CONFORME, SANS_VISAGE, DECALE, PLAT, INDISPONIBLE }

/** Mesures faites sur l'image IR (par AnalyseurIR, avec OpenCV). */
data class MesureIR(val visages: List<Boite>, val contraste: Float?)

object ControleIR {
    fun recaler(b: Boite, p: ParametresIR): Boite {
        val cx = b.x + b.l / 2; val cy = b.y + b.h / 2
        val l = b.l * p.echelle; val h = b.h * p.echelle
        // Centre IR = centre RGB × échelle + décalage ; taille IR = taille RGB × échelle.
        return Boite(cx * p.echelle + p.decalageX - l / 2, cy * p.echelle + p.decalageY - h / 2, l, h)
    }

    /** Verdict pour une image : le visage RGB a-t-il un correspondant crédible en IR ? */
    fun evaluer(boiteRgb: Boite, mesure: MesureIR?, p: ParametresIR): VerdictIR {
        if (mesure == null) return VerdictIR.INDISPONIBLE
        val attendue = recaler(boiteRgb, p)
        val meilleur = mesure.visages.maxOfOrNull { it.recouvrement(attendue) }
            ?: return VerdictIR.SANS_VISAGE
        if (meilleur < p.recouvrementMin) return VerdictIR.DECALE
        if ((mesure.contraste ?: 0f) < p.contrasteMin) return VerdictIR.PLAT
        return VerdictIR.CONFORME
    }

    /**
     * Calibration : estime le décalage moyen entre les deux caméras à partir de paires (RGB, IR) relevées
     * pendant qu'une vraie personne se présente. La médiane écarte les détections aberrantes.
     */
    fun calibrer(paires: List<Pair<Boite, Boite>>, base: ParametresIR = ParametresIR()): ParametresIR {
        require(paires.size >= 5) { "Au moins 5 présentations nécessaires" }
        fun mediane(v: List<Float>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
        val echelle = mediane(paires.map { (r, i) -> i.l / r.l })
        val dx = mediane(paires.map { (r, i) -> (i.x + i.l / 2) - (r.x + r.l / 2) * echelle })
        val dy = mediane(paires.map { (r, i) -> (i.y + i.h / 2) - (r.y + r.h / 2) * echelle })
        return base.copy(decalageX = dx, decalageY = dy, echelle = echelle)
    }

    /** Écart toléré pour considérer deux calibrations comme équivalentes (tests, contrôle de dérive). */
    fun proches(a: ParametresIR, b: ParametresIR, tol: Float = 0.01f) =
        abs(a.decalageX - b.decalageX) < tol && abs(a.decalageY - b.decalageY) < tol && abs(a.echelle - b.echelle) < tol
}

/** Compteur d'images IR conformes pendant un défi, et décision finale. */
class SuiviIR(private val p: ParametresIR) {
    var conformes = 0; private set
    var disponibles = 0; private set
    private val verdicts = mutableMapOf<VerdictIR, Int>()

    fun ajouter(v: VerdictIR) {
        verdicts[v] = (verdicts[v] ?: 0) + 1
        if (v != VerdictIR.INDISPONIBLE) disponibles++
        if (v == VerdictIR.CONFORME) conformes++
    }

    /** null si accepté ; sinon le verdict dominant qui explique le refus. */
    fun refus(): VerdictIR? {
        if (!p.actif) return null
        if (disponibles == 0) return if (p.obligatoire) VerdictIR.INDISPONIBLE else null
        if (conformes >= p.imagesConformesMin) return null
        return verdicts.filterKeys { it != VerdictIR.CONFORME && it != VerdictIR.INDISPONIBLE }
            .maxByOrNull { it.value }?.key ?: VerdictIR.SANS_VISAGE
    }
}
