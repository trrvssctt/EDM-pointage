package app.pointage.borne.ui

import app.pointage.borne.BuildConfig
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.pointage.borne.reconnaissance.Automate
import app.pointage.borne.reconnaissance.CodeFraude
import app.pointage.borne.reconnaissance.CodeInfo
import app.pointage.borne.reconnaissance.EtatBorne
import app.pointage.borne.stockage.ENTREE
import app.pointage.borne.stockage.SORTIE
import app.pointage.borne.synchro.EtatSynchro
import app.pointage.borne.synchro.Reseau
import app.pointage.borne.reconnaissance.Mesures
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Palette relevée sur les maquettes (frontend/tailwind.config). */
internal object Couleurs {
    val kiosque = Color(0xFF0B1430)
    val kiosqueTexte = Color(0xFFB9C5E8)
    val encre = Color(0xFF142040)
    val encreDouce = Color(0xFF4B5878)
    val primaire = Color(0xFF1A3A8F)
    val primairePale = Color(0xFFE6EBF5)
    val primaireVif = Color(0xFF7FA6FF)   // ovale pendant le défi, lisible sur le fond sombre
    val bord = Color(0xFFDCE2EE)
    val succes = Color(0xFF0B6B41)
    val succesPale = Color(0xFFE1F4EA)
    val succesVif = Color(0xFF3DDC97)
    val alerte = Color(0xFF7A4A00)
    val alertePale = Color(0xFFFCEFD2)
    val alerteVif = Color(0xFFF5B942)
    val danger = Color(0xFFA8150D)
    val dangerPale = Color(0xFFFBE3E1)
    val dangerVif = Color(0xFFFF6B61)
}

@Composable
fun EcranBorne(
    etat: EcranEtat,
    previewView: PreviewView,
    surReinitialiser: () -> Unit,
    surChoisirMode: (String) -> Unit,
    surAnnuler: () -> Unit,
    surTechnicien: () -> Unit = {},
) {
    Column(Modifier.fillMaxSize().background(Couleurs.kiosque).padding(20.dp)) {
        EnTete(etat, surReinitialiser, surTechnicien)
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF233868), Color(0xFF0F1A3A)))),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            val couleurOvale = when (val b = etat.borne) {
                is EtatBorne.Succes -> Couleurs.succesVif
                is EtatBorne.Info -> when (b.code) {
                    CodeInfo.DEJA -> Color.White.copy(alpha = 0.7f)
                    CodeInfo.VIVACITE_NON_PROUVEE -> Couleurs.alerteVif
                    else -> Couleurs.dangerVif
                }
                is EtatBorne.Defi -> Couleurs.primaireVif
                is EtatBorne.Refus -> Couleurs.dangerVif
                else -> Color.White.copy(alpha = 0.7f)
            }
            Box(Modifier.width(300.dp).height(390.dp).border(4.dp, couleurOvale, RoundedCornerShape(50)))
        }
        Spacer(Modifier.height(16.dp))
        Column(
            Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { Panneau(etat, surChoisirMode, surAnnuler) }
    }
}

@Composable
private fun EnTete(etat: EcranEtat, surReinitialiser: () -> Unit, surTechnicien: () -> Unit) {
    // Accès technicien discret : 5 appuis sur l'horloge en moins de 3 s, puis la clé du terminal.
    val appuis = remember { mutableListOf<Long>() }
    val compterAppui = {
        val t = System.currentTimeMillis()
        appuis.removeAll { t - it > 3_000 }
        appuis += t
        if (appuis.size >= 5) { appuis.clear(); surTechnicien() }
    }
    var maintenant by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { maintenant = Date(); delay(1_000) } }
    val infos = etat.synchro.infos
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(infos?.siteNom?.ifEmpty { null } ?: "Terminal de pointage", color = Color.White, fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold)
            Text(infos?.terminal?.let { "Terminal $it" } ?: "", color = Couleurs.kiosqueTexte, fontSize = 13.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(SimpleDateFormat("HH:mm", Locale.FRANCE).format(maintenant), color = Color.White,
                fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() },
                    indication = null, onClick = compterAppui))
            PastilleReseau(etat.synchro)
        }
    }
    // Accès technicien discret, remplacé par un geste protégé à l'étape 5 (kiosque).
    if (etat.synchro.reseau == Reseau.REFUSE) {
        Button(onClick = surReinitialiser, modifier = Modifier.padding(top = 8.dp)) { Text("Reconfigurer le terminal") }
    }
}

@Composable
private fun PastilleReseau(s: EtatSynchro) {
    val attente = if (s.nbEnAttente > 0) " · ${s.nbEnAttente} en attente" else ""
    val (texte, fond, encre) = when (s.reseau) {
        Reseau.EN_LIGNE -> Triple("En ligne$attente", Couleurs.succesPale, Couleurs.succes)
        Reseau.SYNCHRO -> Triple("Synchronisation$attente", Couleurs.primairePale, Couleurs.primaire)
        Reseau.CONNEXION -> Triple("Connexion…", Couleurs.primairePale, Couleurs.primaire)
        Reseau.HORS_LIGNE -> Triple("Hors ligne · enregistrement local$attente", Couleurs.alertePale, Couleurs.alerte)
        Reseau.REFUSE -> Triple("Terminal non autorisé", Couleurs.dangerPale, Couleurs.danger)
    }
    Text(texte, color = encre, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(fond).padding(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun ColumnScope.Panneau(etat: EcranEtat, surChoisirMode: (String) -> Unit, surAnnuler: () -> Unit) {
    if (etat.erreurMoteur != null) return Titre("Terminal indisponible", etat.erreurMoteur)
    if (!etat.moteurPret) return Titre("Démarrage…", "Chargement du moteur de reconnaissance.")
    when (val b = etat.borne) {
        EtatBorne.Attente -> {
            Surtitre("POINTAGE AUTOMATIQUE")
            Titre("Regardez la caméra", "Placez votre visage dans l’ovale, puis restez immobile une seconde.")
            Spacer(Modifier.weight(1f))
            ChoixType(etat, surChoisirMode)
        }
        is EtatBorne.Analyse -> {
            Surtitre("ANALYSE")
            Titre("Restez immobile…", null)
            LinearProgressIndicator(progress = { b.progression }, modifier = Modifier.fillMaxWidth().height(8.dp),
                color = Couleurs.primaire, trackColor = Couleurs.primairePale)
        }
        is EtatBorne.Defi -> {
            Surtitre("CONTRÔLE ANTI-FRAUDE")
            Titre(b.consigne, if (b.sensInverse) "Pas dans ce sens : tournez la tête de l’autre côté." else null)
            Spacer(Modifier.weight(1f))
            LinearProgressIndicator(progress = { b.restant }, modifier = Modifier.fillMaxWidth().height(8.dp),
                color = Couleurs.primaire, trackColor = Couleurs.primairePale)
            Text("Ce contrôle empêche le pointage avec une photo ou un écran.", color = Couleurs.encreDouce,
                fontSize = 13.sp)
        }
        is EtatBorne.Refus -> {
            Surtitre("POINTAGE REFUSÉ")
            when (b.code) {
                CodeFraude.CHANGEMENT_VISAGE -> Titre("Changement de visage détecté",
                    "Le visage a changé pendant le contrôle. Un seul agent doit se présenter devant la caméra.")
                else -> Titre("Photo ou écran détecté",
                    "Le visage présenté semble provenir d’une image et non d’une personne présente.")
            }
            Encadre("Tentative enregistrée : elle sera transmise au responsable pour contrôle.",
                Couleurs.dangerPale, Couleurs.danger)
            Spacer(Modifier.weight(1f))
            Fermeture(b, Automate.DUREE_REFUS_MS)
        }
        is EtatBorne.Succes -> {
            Surtitre(if (b.pointage.type == ENTREE) "ENTRÉE ENREGISTRÉE" else "SORTIE ENREGISTRÉE")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(64.dp).clip(CircleShape).background(Couleurs.primairePale), contentAlignment = Alignment.Center) {
                    Text(b.agent.initiales, color = Couleurs.primaire, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.padding(start = 16.dp)) {
                    Text("${b.agent.prenom} ${b.agent.nom}", color = Couleurs.encre, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    Text(b.agent.matricule, color = Couleurs.encre, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
                Spacer(Modifier.weight(1f))
                Text(SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(b.pointage.instantMs), color = Couleurs.encre,
                    fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            }
            Text("Site de rattachement : ${b.agent.siteRattachement}", color = Couleurs.encreDouce, fontSize = 14.sp)
            if (b.horsRattachement) Encadre("Pointage hors de votre site de rattachement.", Couleurs.alertePale, Couleurs.alerte)
            if (b.pointage.horsLigne) Encadre("Enregistré sur le terminal : il sera transmis au retour du réseau.",
                Couleurs.alertePale, Couleurs.alerte)
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = surAnnuler, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text("Ce n'est pas moi", color = Couleurs.danger)
            }
            Fermeture(b, Automate.DUREE_SUCCES_MS)
            LigneMesures(b.mesures, b.pointage.score)
        }
        is EtatBorne.Info -> {
            val prenom = b.agent?.prenom.orEmpty()
            when (b.code) {
                CodeInfo.INCONNU -> Titre("Visage non reconnu", "Votre visage n'est pas enrôlé ou n'a pas pu être " +
                    "reconnu. Rapprochez-vous de la caméra ou adressez-vous au service RH.")
                CodeInfo.DEJA -> Titre("Bonjour $prenom", "Votre pointage vient déjà d'être enregistré.")
                CodeInfo.NON_AUTORISE -> Titre("Pointage non autorisé sur ce site",
                    "$prenom, vous n'êtes pas autorisé(e) à pointer sur ce site. Adressez-vous à votre responsable.")
                CodeInfo.GALERIE_VIDE -> Titre("Terminal non initialisé", "Aucun agent enrôlé n'est encore disponible " +
                    "sur ce terminal. Une synchronisation avec le serveur central est nécessaire.")
                CodeInfo.CONTESTE -> Titre("Pointage annulé", "Votre pointage a été annulé. Placez-vous à nouveau " +
                    "devant la caméra ou adressez-vous à votre responsable.")
                CodeInfo.VIVACITE_NON_PROUVEE -> Titre("Vérification non aboutie",
                    "$prenom, le contrôle n’a pas pu être validé. Recommencez en suivant la consigne affichée.")
            }
            Spacer(Modifier.weight(1f))
            Fermeture(b, Automate.DUREE_INFO_MS)
            if (b.mesures != null && b.score != null) LigneMesures(b.mesures, b.score)
        }
    }
}

/** Sélecteur Entrée / Sortie : choix manuel valable 30 s, sinon type déduit du dernier pointage. */
@Composable
private fun ChoixType(etat: EcranEtat, surChoisirMode: (String) -> Unit) {
    val choisi = etat.modeChoisi
    Text("Type de pointage", color = Couleurs.encreDouce, fontSize = 13.sp)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, Couleurs.bord, RoundedCornerShape(10.dp))) {
        for (type in listOf(ENTREE, SORTIE)) {
            val actif = choisi == type
            Box(
                Modifier.weight(1f).height(48.dp).background(if (actif) Couleurs.primaire else Color.White)
                    .clickable { surChoisirMode(type) },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (type == ENTREE) "Entrée" else "Sortie", color = if (actif) Color.White else Couleurs.encre,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    Text(if (choisi != null) "Choix manuel, valable 30 secondes." else "Détecté automatiquement d’après votre dernier pointage.",
        color = Couleurs.encreDouce, fontSize = 12.sp)
}

@Composable
private fun Encadre(texte: String, fond: Color, encre: Color) =
    Text(texte, color = encre, fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(fond).padding(12.dp))

/** « Cet écran se ferme dans N s », décompté depuis l'apparition de l'état. */
@Composable
private fun Fermeture(cle: EtatBorne, dureeMs: Long) {
    var restant by remember(cle) { mutableStateOf((dureeMs / 1000).toInt()) }
    LaunchedEffect(cle) { while (restant > 0) { delay(1_000); restant-- } }
    Text("Cet écran se ferme dans $restant s", color = Couleurs.encreDouce, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
}

@Composable
private fun LigneMesures(m: Mesures, score: Float) {
    // Mesures techniques : utiles au réglage, mais jamais montrées aux agents (le score aiderait à tromper la borne).
    if (!BuildConfig.DEBUG) return
    Text("Score %.2f · détection %d ms · signature + identification %d ms · total %d ms".format(
        Locale.FRANCE, score, m.detectionMs, m.reconnaissanceMs, m.depuisPresentationMs),
        color = Couleurs.encreDouce, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
}

@Composable
private fun Surtitre(texte: String) =
    Text(texte, color = Couleurs.encreDouce, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)

@Composable
private fun Titre(titre: String, texte: String?) {
    Text(titre, color = Couleurs.encre, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp)
    if (texte != null) Text(texte, color = Couleurs.encreDouce, fontSize = 16.sp)
}

/** Provisionnement : adresse de l'API et clé du terminal (fichier terminal/config/<CODE>.json). */
@Composable
fun EcranProvisionnement(etat: EcranEtat, surValider: (String, String) -> Unit) {
    var url by remember { mutableStateOf("") }
    var cle by remember { mutableStateOf("") }
    val valider = { surValider(url, cle) }
    // Défilement + imePadding : le bouton reste accessible quand le clavier est ouvert.
    Column(
        Modifier.fillMaxSize().background(Couleurs.kiosque).imePadding().verticalScroll(rememberScrollState())
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surtitre("PROVISIONNEMENT")
            Titre("Configuration du terminal", "Renseignez l'adresse de l'API et la clé fournie à la création du terminal.")
            OutlinedTextField(url, { url = it }, label = { Text("Adresse de l'API") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(cle, { cle = it }, label = { Text("Clé du terminal") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { valider() }), modifier = Modifier.fillMaxWidth())
            etat.erreurConfiguration?.let { Text(it, color = Couleurs.danger) }
            Button(onClick = valider, enabled = !etat.verificationEnCours, modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Couleurs.primaire)) { Text(if (etat.verificationEnCours) "Vérification de la connexion…" else "Enregistrer") }
        }
    }
}

@Composable
fun EcranPermission(surDemander: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Couleurs.kiosque).padding(32.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Accès à la caméra requis", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
        Button(onClick = surDemander) { Text("Autoriser") }
    }
}
