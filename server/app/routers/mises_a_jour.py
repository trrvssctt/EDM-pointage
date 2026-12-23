"""Mise à jour à distance de l'application des bornes Android.

L'administrateur dépose un APK (signé avec la clé des bornes), puis le publie. Chaque borne interroge
GET /api/terminal/mise-a-jour : si la version publiée est plus récente que la sienne, elle télécharge l'APK,
vérifie taille et empreinte SHA-256, puis l'installe quand personne ne pointe. Android refuse de lui-même un
APK signé par une autre clé ou plus ancien que la version installée.
"""
import hashlib
import os
import uuid

from fastapi import APIRouter, Depends, HTTPException, Request
from sqlalchemy.orm import Session

from server.app.config import DOSSIER_MISES_A_JOUR
from server.app.database import get_db
from server.app.models import Terminal, TypeAppareil, Utilisateur, VersionBorne
from server.app.schemas import VersionBorneSortie
from server.app.securite import auditer, exiger_droit
from server.app.services.apk import ApkInvalide, lire_manifeste

router = APIRouter(prefix="/api/mises-a-jour", tags=["Mises à jour des bornes"])
GERER = exiger_droit("sites.gerer")
PAQUET_BORNE = "app.pointage.borne"
TAILLE_MAX = 200 * 1024 * 1024


def chemin(v: VersionBorne):
    return DOSSIER_MISES_A_JOUR / v.fichier


def _liste(db: Session) -> list[VersionBorneSortie]:
    comptes: dict[str, int] = {}
    for t in db.query(Terminal).filter(Terminal.type == TypeAppareil.BORNE, Terminal.actif.is_(True)):
        comptes[t.version] = comptes.get(t.version, 0) + 1
    return [VersionBorneSortie.model_validate(v).model_copy(update={"nb_bornes": comptes.get(f"android-{v.version}", 0)})
            for v in db.query(VersionBorne).order_by(VersionBorne.version_code.desc())]


@router.get("", response_model=list[VersionBorneSortie])
def lister(_: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    return _liste(db)


@router.post("", response_model=list[VersionBorneSortie], status_code=201)
async def deposer(request: Request, notes: str = "", acteur: Utilisateur = Depends(GERER),
                  db: Session = Depends(get_db)):
    """Corps : le fichier APK brut (Content-Type application/vnd.android.package-archive), 200 Mo au plus.
    Le paquet, le versionCode et la version sont lus dans le manifeste de l'APK."""
    DOSSIER_MISES_A_JOUR.mkdir(parents=True, exist_ok=True)
    temporaire = DOSSIER_MISES_A_JOUR / f".depot-{uuid.uuid4().hex}"
    empreinte, taille = hashlib.sha256(), 0
    try:
        with open(temporaire, "wb") as f:
            async for morceau in request.stream():
                taille += len(morceau)
                if taille > TAILLE_MAX:
                    raise HTTPException(413, "APK trop volumineux (200 Mo maximum)")
                empreinte.update(morceau)
                f.write(morceau)
        try:
            manifeste = lire_manifeste(temporaire)
        except ApkInvalide as e:
            raise HTTPException(400, str(e)) from e
        if manifeste["paquet"] != PAQUET_BORNE:
            raise HTTPException(400, f"Cet APK n'est pas l'application de borne ({manifeste['paquet']})")
        plus_recente = db.query(VersionBorne).order_by(VersionBorne.version_code.desc()).first()
        if plus_recente and manifeste["version_code"] <= plus_recente.version_code:
            raise HTTPException(409, f"Le versionCode doit dépasser celui de la version {plus_recente.version} "
                                     f"({plus_recente.version_code}) : les bornes ne reviennent jamais en arrière")
        fichier = f"borne-{manifeste['version_code']}.apk"
        os.replace(temporaire, DOSSIER_MISES_A_JOUR / fichier)
    finally:
        temporaire.unlink(missing_ok=True)
    db.add(VersionBorne(version_code=manifeste["version_code"], version=manifeste["version"] or str(manifeste["version_code"]),
                        sha256=empreinte.hexdigest(), taille=taille, fichier=fichier, notes=notes[:500],
                        deposee_par=acteur.identifiant))
    auditer(db, acteur.identifiant, "DEPOT_VERSION_BORNE", f"{manifeste['version']} ({manifeste['version_code']})", request)
    db.commit()
    return _liste(db)


@router.post("/{version_id}/publier", response_model=list[VersionBorneSortie])
def publier(version_id: int, request: Request, acteur: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    v = db.get(VersionBorne, version_id)
    if v is None:
        raise HTTPException(404, "Version introuvable")
    if not chemin(v).exists():
        raise HTTPException(409, "Fichier de l'APK introuvable sur le serveur : déposez-le à nouveau")
    db.query(VersionBorne).update({VersionBorne.publiee: False})
    v.publiee = True
    auditer(db, acteur.identifiant, "PUBLICATION_VERSION_BORNE", v.version, request)
    db.commit()
    return _liste(db)


@router.post("/depublier", response_model=list[VersionBorneSortie])
def depublier(request: Request, acteur: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    """Suspend la distribution (les bornes déjà mises à jour le restent)."""
    db.query(VersionBorne).update({VersionBorne.publiee: False})
    auditer(db, acteur.identifiant, "SUSPENSION_MISES_A_JOUR", request=request)
    db.commit()
    return _liste(db)


@router.delete("/{version_id}", response_model=list[VersionBorneSortie])
def supprimer(version_id: int, request: Request, acteur: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    v = db.get(VersionBorne, version_id)
    if v is None:
        raise HTTPException(404, "Version introuvable")
    if v.publiee:
        raise HTTPException(409, "Retirez d'abord la publication de cette version")
    chemin(v).unlink(missing_ok=True)
    db.delete(v)
    auditer(db, acteur.identifiant, "SUPPRESSION_VERSION_BORNE", v.version, request)
    db.commit()
    return _liste(db)


def version_publiee(db: Session) -> VersionBorne | None:
    return db.query(VersionBorne).filter(VersionBorne.publiee.is_(True)).first()
