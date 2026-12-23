# Borne Android (Yecon TR08AC)

Application de borne native en Kotlin pour les terminaux Android 7.1.2 (API 25, RK3399) du client.
Elle remplace la borne Python (`terminal/`) **sans modifier l'API centrale** : même authentification
(`X-Terminal-Key`), mêmes modèles, même prétraitement. Voir le brief `Mise_ajour.md`.

## État : étapes 2 à 5 faites

| Fait | À venir |
|---|---|
| Capture RGB (CameraX, analyse 640 × 480) ; reconnaissance YuNet + SFace identique au serveur | Branchement du vrai flux IR du TR08AC (à faire sur l'appareil) |
| **Pointages enregistrés** : anti-rebond 60 s, droits multisite, ENTRÉE / SORTIE d'après le dernier pointage du jour (local ou serveur), choix manuel 30 s, « Ce n'est pas moi » | Étape 6 : relais / Wiegand (option, selon l'interface du TR08AC) |
| **File hors ligne** (Room) : pointages, tentatives rejetées, annulations ; purge des éléments transmis après 30 jours | Étape 7 : tests sur un vrai TR08AC |
| **Synchronisation** toutes les 10 s et aussitôt après un pointage, par lots de 200, idempotente par UUID ; WorkManager relance l'envoi au retour du réseau | |
| Galerie et identité du site en cache (galerie chiffrée par le Keystore) : la borne démarre et pointe sans réseau | |
| Provisionnement : connexion testée avant l'enregistrement ; clé chiffrée par le Keystore | |
| **Kiosque** : Device Owner, verrouillage (Lock Task), écran d'accueil imposé, démarrage au boot, relance après arrêt, veille, menu technicien, mise à jour silencieuse de l'APK | |
| **Anti-fraude** : défi de vivacité tiré au hasard (rotation de la tête avec retour face, ou clignement) avant tout pointage ; identité revérifiée à la fin ; contrôle IR pendant le défi | |

Correspondance avec la borne Python : `noyau/NoyauBorne.kt` ↔ `terminal/noyau.py`,
`synchro/Synchroniseur.kt` ↔ `terminal/synchronisation.py`, `stockage/` ↔ `terminal/stockage_local.py`,
`reconnaissance/Automate.kt` ↔ l'automate de `terminal/service.py`.

## Compiler

Prérequis : JDK 17+, SDK Android (platform 35), modèles présents dans `../models` (`./setup.sh`).
Le build les copie dans l'APK ; ils ne sont pas versionnés.

```bash
./gradlew testDebugUnitTest          # tests JVM : galerie, automate, vivacité, IR, file, synchro
./gradlew assembleDebug              # APK de développement (ARM + x86_64, HTTP autorisé)
./gradlew assembleRelease            # APK distribué (ARM seulement, HTTPS obligatoire, R8)
./gradlew connectedDebugAndroidTest  # sur appareil ou émulateur : concordance, OpenCV anti-fraude, file Room
# Bout en bout avec un vrai serveur (hors ligne, retour du réseau, renvoi sans doublon, annulation) :
./gradlew connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.url=http://10.0.2.2:8000 \
    -Pandroid.testInstrumentationRunnerArguments.cle=edmt_...
```

Sur cette machine, ne pas compiler pendant que l'émulateur tourne : la mémoire ne suffit pas aux deux.

**Tester sans caméra (version debug uniquement)** : une image déposée par ADB remplace la caméra, comme
`--camera video.mp4` de la borne Python. Le visage doit faire au moins 90 px de large.

```bash
adb push visage.jpg /sdcard/Android/data/app.pointage.borne/files/image_test.jpg
```

## Concordance avec le serveur

Les signatures calculées sur la borne doivent être comparables à celles de l'enrôlement.
`MoteurFacialConcordanceTest` compare la signature Kotlin de `tests/donnees/visage_test.jpg` à celle
du moteur Python, enregistrée dans `outils/reference_visage_test.json`. Résultat mesuré : similarité **0,9999999**
(OpenCV 4.12.0 des deux côtés).

Si le serveur change de modèle, de seuils ou de version d'OpenCV : reporter les valeurs dans
`reconnaissance/Parametres.kt`, puis régénérer la référence :

```bash
python borne-android/outils/generer_reference.py   # depuis la racine, avec l'environnement du serveur
```

## Anti-fraude (étape 4)

Après l'identification, et avant d'enregistrer quoi que ce soit, la borne demande un défi de vivacité
(`reconnaissance/Vivacite.kt`, d'après `common/vivacite.py`) ; la règle de fraude est celle du poste web :

| Situation | Écran | Transmis au serveur |
|---|---|---|
| Défi réussi, même personne, IR conforme | Succès | pointage |
| Visage resté rigide pendant tout le défi (photo, écran) | Refus 20 s, ovale rouge | tentative `ECHEC_VIVACITE` |
| Pas de visage cohérent en IR (écran de téléphone, photo plate) | Refus 20 s | tentative `ECHEC_VIVACITE` |
| La personne change pendant le défi | Refus 20 s | tentative `CHANGEMENT_VISAGE` |
| Vraie personne qui bouge sans réussir le défi | « Vérification non aboutie », recommencer | rien |
| La personne s'en va pendant le défi | retour à l'attente | rien |

Ces motifs existent déjà côté serveur et l'administration les compte comme fraudes : aucun changement d'API.

**Infrarouge** (`reconnaissance/ControleIR.kt`) : le visage RGB, recalé par la calibration (décalage, échelle),
doit avoir un visage correspondant dans l'image IR, avec un contraste suffisant. `Trame.ir` vaut `null` tant
que la caméra IR du TR08AC n'est pas branchée (second `cameraId`, UVC ou SDK du fabricant : à identifier sur
l'appareil) ; le contrôle est alors ignoré, sauf si `obligatoire` est activé. `ControleIR.calibrer` estime le
décalage à partir de quelques présentations réelles.

**Réglages à distance** : l'administration (*Paramètres → Anti-fraude des bornes* pour les réglages communs,
*Sites et terminaux → Calibration infrarouge* pour chaque borne) les enregistre côté serveur (`/api/anti-fraude`),
qui les ajoute à `GET /api/terminal/configuration` sous la clé `anti_fraude` (ajout rétrocompatible : la borne
Python l'ignore). Seules les valeurs choisies sont envoyées ; sans elles, la borne applique ses défauts. La borne
les lit avec `reseau/ParametresJson.kt` (valeurs ramenées dans des bornes) et les garde en cache hors ligne.

Test sur appareil de la détection des yeux sur une vraie photo (non versionnée) :

```bash
adb push photo.jpg /data/local/tmp/yeux.jpg
./gradlew connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.image_yeux=/data/local/tmp/yeux.jpg \
    -Pandroid.testInstrumentationRunnerArguments.yeux_attendus=2   # valeur donnée par yeux_ouverts() en Python
```

Avec la source d'image fixe (debug), le visage ne bouge jamais : la borne affiche le défi puis « Photo ou écran
détecté », ce qui est le comportement attendu.

## Kiosque et exploitation (étape 5)

**Installation sur une borne** (une fois, par ADB, sans compte Google sur l'appareil) :

```bash
adb install borne.apk
adb shell dpm set-device-owner app.pointage.borne/.kiosque.AdminBorne
```

Ensuite, la borne :
- démarre directement sur l'écran de pointage (elle devient l'écran d'accueil), au boot comme après une mise à jour ;
- se verrouille dès qu'elle est configurée : pas de barre d'état, pas de bouton Accueil / Récents, Retour sans effet,
  pas d'écran de verrouillage, écran allumé sur secteur, heure réseau imposée, mode sans échec, carte SD et
  transfert USB bloqués ;
- se relance seule après un arrêt inattendu (3 s, puis plus lentement si les arrêts se répètent), et une veille
  la ramène au premier plan chaque minute si besoin.

Sans Device Owner (téléphone de test, terminal qui le refuse), seul le plein écran s'applique.

**Menu technicien** : 5 appuis rapides sur l'horloge, puis la clé du terminal (5 erreurs : blocage 5 min).
Il affiche l'état de la borne et permet de synchroniser, rechercher une mise à jour, ouvrir les paramètres Android
(10 min au plus, « Accueil » ramène sur la borne reverrouillée), **désactiver ADB** (à faire après l'installation,
brief section 8) et **retirer la borne** (efface clé, agents et file locale, lève le mode kiosque ; révoquer
ensuite la clé dans l'administration).

**Mise à jour à distance** : toutes les 6 h, la borne interroge le serveur, télécharge la nouvelle version,
vérifie taille et empreinte SHA-256, attend une minute sans pointage, puis l'installe en silence et redémarre.
On dépose l'APK dans l'administration (*Sites et terminaux → Mises à jour des bornes Android*), puis on le
publie ; le serveur lit lui-même le paquet et la version dans l'APK et refuse un versionCode qui ne dépasse pas
le précédent. L'administration indique combien de bornes sont déjà à jour. Routes utilisées par la borne :

| Route (en-tête `X-Terminal-Key`) | Réponse |
|---|---|
| `GET /api/terminal/mise-a-jour` | `{"version_code": 11, "version": "0.11.0", "sha256": "…", "taille": 95642587}`, ou 204 si rien n'est publié |
| `GET /api/terminal/mise-a-jour/apk` | le fichier APK |

Chaque APK publié doit avoir un `versionCode` supérieur (`-Pborne.versionCode=…`) et être **signé avec la même
clé** que la borne installée, sinon Android le refuse. Cette clé se crée une fois, se garde hors du dépôt et se
sauvegarde : la perdre empêche toute mise à jour à distance.

```bash
keytool -genkeypair -keystore ~/cles/borne.jks -alias borne -keyalg RSA -keysize 4096 -validity 10000
# ~/.gradle/gradle.properties : borne.keystore=/home/…/cles/borne.jks et borne.keystore.motDePasse=…
./gradlew assembleRelease -Pborne.versionCode=11 -Pborne.versionName=0.11.0
```

Journaux : la borne n'écrit que dans le journal système d'Android (tampon circulaire, sans fichier), sans clé,
image ni nom d'agent ; la version distribuée retire les messages de débogage.

Version debug uniquement : `adb shell am broadcast -n app.pointage.borne/.PlantageTest` provoque un arrêt pour
tester la relance.

## Provisionnement

Au premier lancement : adresse de l'API (`https://…`) et clé du terminal (`edmt_…`, créée dans
*Sites et terminaux*). En développement sur émulateur, le serveur local est joignable à `http://10.0.2.2:8000`.

## Points à confirmer sur un vrai TR08AC

- Identifiant de la caméra RGB : la borne prend la caméra avant, sinon arrière, sinon la première trouvée.
- Orientation des images (rotation fournie par CameraX) et durée réelle détection + reconnaissance sur RK3399.
- Acceptation du certificat TLS de l'API par Android 7.1.2.
- Caméra infrarouge : comment l'ouvrir, résolution, alignement avec la caméra RGB (calibration), seuil de contraste.
- Rotation de la tête : sens selon que l'image de la caméra est inversée ou non (`cameraMiroir`).
- `dpm set-device-owner` accepté par le système du fabricant (sinon : plein écran seulement) ; relance au boot sur Android 7.1.
- Taille de l'APK distribué (59 Mo, dont OpenCV) : on pourra publier un APK par architecture si besoin.
