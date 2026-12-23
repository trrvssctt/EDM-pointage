"""Réglages anti-fraude des bornes Android : communs, surchargés borne par borne, fusionnés pour /configuration."""
import json

from sqlalchemy.orm import Session

from server.app.models import ReglagesAntiFraude as Ligne
from server.app.schemas import ReglagesAntiFraude

# Valeurs par défaut de la borne (borne-android : Vivacite.kt, ControleIR.kt), affichées dans l'administration.
DEFAUTS = {
    "vivacite": {"ecart_requis": 0.13, "images_consecutives": 3, "duree_max_s": 10, "retour_face": True,
                 "amplitude_photo": 0.06, "defis": ["tourner", "cligner"]},
    "ir": {"actif": True, "obligatoire": False, "decalage_x": 0.0, "decalage_y": 0.0, "echelle": 1.0,
           "recouvrement_min": 0.35, "contraste_min": 12, "images_conformes_min": 3},
}


def _ligne(db: Session, terminal_id: int | None) -> Ligne | None:
    return db.query(Ligne).filter(Ligne.terminal_id.is_(None) if terminal_id is None
                                  else Ligne.terminal_id == terminal_id).first()


def lire(db: Session, terminal_id: int | None = None) -> ReglagesAntiFraude:
    ligne = _ligne(db, terminal_id)
    return ReglagesAntiFraude.model_validate(json.loads(ligne.donnees)) if ligne else ReglagesAntiFraude()


def tous_les_terminaux(db: Session) -> dict[int, ReglagesAntiFraude]:
    return {l.terminal_id: ReglagesAntiFraude.model_validate(json.loads(l.donnees))
            for l in db.query(Ligne).filter(Ligne.terminal_id.isnot(None))}


def enregistrer(db: Session, reglages: ReglagesAntiFraude, acteur: str, terminal_id: int | None = None) -> None:
    """Remplace les réglages (un champ laissé vide reprend la valeur par défaut). Sans valeur : ligne supprimée."""
    valeurs = _explicites(reglages)
    ligne = _ligne(db, terminal_id)
    if not valeurs:
        if ligne is not None:
            db.delete(ligne)
        return
    if ligne is None:
        ligne = Ligne(terminal_id=terminal_id)
        db.add(ligne)
    ligne.donnees = json.dumps(valeurs)
    ligne.modifie_par = acteur


def pour_terminal(db: Session, terminal_id: int) -> dict:
    """Bloc « anti_fraude » de /api/terminal/configuration : réglages communs, puis ceux de la borne par-dessus.
    Seules les valeurs choisies sont envoyées : vide, la borne applique ses propres valeurs par défaut."""
    communs, propres = _explicites(lire(db)), _explicites(lire(db, terminal_id))
    return {partie: {**communs.get(partie, {}), **propres.get(partie, {})}
            for partie in ("vivacite", "ir") if communs.get(partie) or propres.get(partie)}


def _explicites(r: ReglagesAntiFraude) -> dict:
    return {k: v for k, v in r.model_dump(exclude_none=True).items() if v}
