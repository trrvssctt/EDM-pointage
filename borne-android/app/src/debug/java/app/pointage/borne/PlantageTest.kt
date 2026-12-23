package app.pointage.borne

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Version debug uniquement : provoque un arrêt inattendu pour tester la relance automatique.
 *  adb shell am broadcast -n app.pointage.borne/.PlantageTest */
class PlantageTest : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) = throw IllegalStateException("Plantage de test")
}
