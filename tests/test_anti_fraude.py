"""Réglages anti-fraude des bornes Android : administration, droits, transmission dans /configuration."""
from server.app.database import SessionLocale
from server.app.models import JournalAudit
from tests.conftest import CLE_KATI, CLE_SIEGE, jeton


def config(client, cle=CLE_SIEGE):
    r = client.get("/api/terminal/configuration", headers={"X-Terminal-Key": cle})
    assert r.status_code == 200, r.text
    return r.json()


def test_sans_reglage_la_borne_garde_ses_defauts(client, admin):
    assert config(client)["anti_fraude"] == {}
    r = client.get("/api/anti-fraude", headers=admin).json()
    assert r["defauts"]["vivacite"]["ecart_requis"] == 0.13
    assert r["communs"] == {"vivacite": {k: None for k in r["communs"]["vivacite"]},
                            "ir": {k: None for k in r["communs"]["ir"]}}


def test_reglages_communs_puis_calibration_propre_a_une_borne(client, admin):
    r = client.put("/api/anti-fraude", headers=admin,
                   json={"vivacite": {"duree_max_s": 8, "defis": ["cligner", "tourner"]}, "ir": {"obligatoire": True}})
    assert r.status_code == 200, r.text
    attendu = {"vivacite": {"duree_max_s": 8, "defis": ["tourner", "cligner"]}, "ir": {"obligatoire": True}}
    assert config(client)["anti_fraude"] == attendu
    assert config(client, CLE_KATI)["anti_fraude"] == attendu

    id_siege = next(t["id"] for t in client.get("/api/terminaux", headers=admin).json() if t["code"] == "T-SIEGE")
    r = client.put(f"/api/anti-fraude/terminaux/{id_siege}", headers=admin,
                   json={"ir": {"decalage_x": 0.04, "echelle": 0.9, "obligatoire": False}})
    assert r.status_code == 200, r.text
    assert r.json()["terminaux"][str(id_siege)]["ir"]["decalage_x"] == 0.04
    # La borne reçoit les réglages communs, et les siens par-dessus.
    assert config(client)["anti_fraude"] == {"vivacite": {"duree_max_s": 8, "defis": ["tourner", "cligner"]},
                                             "ir": {"obligatoire": False, "decalage_x": 0.04, "echelle": 0.9}}
    assert config(client, CLE_KATI)["anti_fraude"] == attendu

    # Corps vide : retour aux réglages communs, puis aux défauts.
    client.put(f"/api/anti-fraude/terminaux/{id_siege}", headers=admin, json={})
    assert config(client)["anti_fraude"] == attendu
    client.put("/api/anti-fraude", headers=admin, json={})
    assert config(client)["anti_fraude"] == {}

    with SessionLocale() as db:
        journal = [j.details for j in db.query(JournalAudit).filter_by(action="MODIFICATION_ANTI_FRAUDE")]
    assert len(journal) == 4 and journal[1].startswith("T-SIEGE : ir.obligatoire=False")


def test_valeurs_hors_limites_refusees(client, admin):
    for corps in ({"vivacite": {"ecart_requis": 0.9}}, {"vivacite": {"defis": ["sourire"]}},
                  {"vivacite": {"defis": []}}, {"ir": {"decalage_x": 2}}, {"ir": {"images_conformes_min": 0}}):
        assert client.put("/api/anti-fraude", headers=admin, json=corps).status_code == 422, corps
    assert config(client)["anti_fraude"] == {}


def test_reserve_aux_administrateurs(client, admin):
    drh = jeton(client, "drh", "Drh@2026")
    assert client.get("/api/anti-fraude", headers=drh).status_code == 403
    assert client.put("/api/anti-fraude", headers=drh, json={"ir": {"obligatoire": True}}).status_code == 403
    assert client.get("/api/anti-fraude").status_code == 401
    assert client.put("/api/anti-fraude/terminaux/999", headers=admin, json={}).status_code == 404
