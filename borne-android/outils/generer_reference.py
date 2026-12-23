"""Signature de référence calculée par le moteur Python du serveur, pour le test de concordance Android.

Usage (depuis la racine du dépôt, avec l'environnement du serveur) :
    python borne-android/outils/generer_reference.py

Écrit borne-android/outils/reference_visage_test.json, lu par MoteurFacialConcordanceTest.
"""
import json
import sys
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(RACINE))

import cv2  # noqa: E402

from common.moteur_facial import MoteurFacial, vecteur_vers_b64  # noqa: E402

image = cv2.imread(str(RACINE / "tests" / "donnees" / "visage_test.jpg"))
moteur = MoteurFacial()
visage = moteur.visage_principal(image)
if visage is None:
    sys.exit("Aucun visage détecté dans l'image de test")
reference = {
    "opencv": cv2.__version__,
    "image": [int(image.shape[1]), int(image.shape[0])],
    "visage": [float(v) for v in visage.brut],
    "gabarit": vecteur_vers_b64(moteur.gabarit(image, visage)),
}
sortie = Path(__file__).with_name("reference_visage_test.json")
sortie.write_text(json.dumps(reference, indent=2) + "\n")
print(f"Référence écrite : {sortie} (OpenCV {cv2.__version__}, visage {visage.boite}, score {visage.score:.3f})")
