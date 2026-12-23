package app.pointage.borne.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Actions qui touchent à l'activité (verrouillage, écran des paramètres Android). */
class ActionsAppareil(val ouvrirParametres: () -> Unit)

/**
 * Menu technicien, ouvert par 5 appuis sur l'horloge. L'accès demande la clé du terminal : c'est le seul
 * secret de la borne, connu de l'installateur, et aucun code supplémentaire n'est stocké.
 */
@Composable
fun MenuTechnicien(modele: BorneViewModel, appareil: ActionsAppareil, surFermer: () -> Unit) {
    var ouvert by remember { mutableStateOf(false) }
    var cle by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val portee = rememberCoroutineScope()

    confirmation?.let { (texte, action) ->
        AlertDialog(onDismissRequest = { confirmation = null },
            title = { Text("Confirmer") }, text = { Text(texte) },
            confirmButton = { TextButton({ confirmation = null; action() }) { Text("Confirmer") } },
            dismissButton = { TextButton({ confirmation = null }) { Text("Annuler") } })
        return
    }

    if (!ouvert) {
        AlertDialog(onDismissRequest = surFermer, title = { Text("Accès technicien") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Saisissez la clé du terminal.")
                    OutlinedTextField(cle, { cle = it; message = null }, singleLine = true, label = { Text("Clé du terminal") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    message?.let { Text(it, color = Couleurs.danger, fontSize = 13.sp) }
                }
            },
            confirmButton = { TextButton({ message = modele.ouvrirTechnicien(cle); if (message == null) ouvert = true; cle = "" }) { Text("Valider") } },
            dismissButton = { TextButton(surFermer) { Text("Annuler") } })
        return
    }

    AlertDialog(onDismissRequest = surFermer, title = { Text("Maintenance de la borne") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                modele.infosTechnicien().forEach { (libelle, valeur) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(libelle, fontSize = 14.sp); Text(valeur, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                message?.let { Text(it, color = Couleurs.primaire, fontSize = 13.sp) }
                Button({ modele.synchroniserMaintenant(); message = "Synchronisation demandée." }, Modifier.fillMaxWidth()) {
                    Text("Synchroniser maintenant")
                }
                Button({ message = "Recherche…"; portee.launch { message = modele.rechercherMiseAJour() } }, Modifier.fillMaxWidth()) {
                    Text("Rechercher une mise à jour")
                }
                OutlinedButton({ surFermer(); appareil.ouvrirParametres() }, Modifier.fillMaxWidth()) {
                    Text("Paramètres Android (réseau, date)")
                }
                OutlinedButton({
                    confirmation = "Désactiver le débogage ADB ? L'accès par câble ne sera plus possible ; " +
                        "les mises à jour passeront par le serveur." to {
                        message = if (modele.desactiverAdb()) "Débogage ADB désactivé." else "Impossible : la borne n'est pas Device Owner."
                    }
                }, Modifier.fillMaxWidth()) { Text("Désactiver ADB") }
                OutlinedButton({
                    confirmation = "Retirer la borne ? La clé, la liste des agents et les pointages non transmis seront " +
                        "effacés, et le mode kiosque sera levé. Pensez ensuite à révoquer la clé dans l'administration." to {
                        surFermer(); modele.retirer()
                    }
                }, Modifier.fillMaxWidth()) { Text("Retirer la borne", color = Couleurs.danger) }
            }
        },
        confirmButton = { TextButton(surFermer) { Text("Fermer") } })
}
