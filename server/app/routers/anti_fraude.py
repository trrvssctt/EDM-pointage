"""Réglages anti-fraude des bornes Android (défi de vivacité, contrôle infrarouge), modifiables à distance.
Les bornes les reçoivent à leur prochaine synchronisation (GET /api/terminal/configuration, clé « anti_fraude »)."""
from fastapi import APIRouter, Depends, HTTPException, Request
from sqlalchemy.orm import Session

from server.app.database import get_db
from server.app.models import Terminal, Utilisateur
from server.app.schemas import ReglagesAntiFraude, ReglagesAntiFraudeSortie
from server.app.securite import auditer, exiger_droit
from server.app.services import anti_fraude

router = APIRouter(prefix="/api/anti-fraude", tags=["Anti-fraude des bornes"])
GERER = exiger_droit("sites.gerer")


def _sortie(db: Session) -> ReglagesAntiFraudeSortie:
    return ReglagesAntiFraudeSortie(defauts=anti_fraude.DEFAUTS, communs=anti_fraude.lire(db),
                                    terminaux=anti_fraude.tous_les_terminaux(db))


@router.get("", response_model=ReglagesAntiFraudeSortie)
def lire(_: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    return _sortie(db)


@router.put("", response_model=ReglagesAntiFraudeSortie)
def modifier_communs(reglages: ReglagesAntiFraude, request: Request, acteur: Utilisateur = Depends(GERER),
                     db: Session = Depends(get_db)):
    anti_fraude.enregistrer(db, reglages, acteur.identifiant)
    auditer(db, acteur.identifiant, "MODIFICATION_ANTI_FRAUDE", _resume(reglages), request)
    db.commit()
    return _sortie(db)


@router.put("/terminaux/{terminal_id}", response_model=ReglagesAntiFraudeSortie)
def modifier_terminal(terminal_id: int, reglages: ReglagesAntiFraude, request: Request,
                      acteur: Utilisateur = Depends(GERER), db: Session = Depends(get_db)):
    """Surcharge propre à une borne (typiquement la calibration infrarouge). Corps vide : retour aux réglages communs."""
    terminal = db.get(Terminal, terminal_id)
    if terminal is None:
        raise HTTPException(404, "Terminal introuvable")
    anti_fraude.enregistrer(db, reglages, acteur.identifiant, terminal_id)
    auditer(db, acteur.identifiant, "MODIFICATION_ANTI_FRAUDE", f"{terminal.code} : {_resume(reglages)}", request)
    db.commit()
    return _sortie(db)


def _resume(r: ReglagesAntiFraude) -> str:
    valeurs = r.model_dump(exclude_none=True)
    return ", ".join(f"{p}.{k}={v}" for p, d in valeurs.items() for k, v in d.items()) or "valeurs par défaut"
