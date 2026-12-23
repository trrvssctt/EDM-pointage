"""Mise à jour à distance des bornes Android : dépôt d'APK, publication, distribution aux bornes."""
import glob
import hashlib
import io
import struct
import zipfile

import pytest

from server.app.services.apk import ApkInvalide, lire_manifeste
from tests.conftest import CLE_SIEGE, jeton

BORNE = {"X-Terminal-Key": CLE_SIEGE}


def axml(paquet: str, version_code: int, version: str) -> bytes:
    """Manifeste binaire Android minimal : <manifest package=… versionCode=… versionName=…/>."""
    chaines = ["manifest", "package", "versionCode", "versionName", paquet, version]
    donnees, decalages = b"", []
    for c in chaines:
        decalages.append(len(donnees))
        donnees += struct.pack("<H", len(c)) + c.encode("utf-16-le") + b"\0\0"
    donnees += b"\0" * (-len(donnees) % 4)
    debut = 28 + 4 * len(chaines)
    pool = struct.pack("<HHIIIIII", 0x0001, 28, debut + len(donnees), len(chaines), 0, 0, debut, 0)
    pool += struct.pack(f"<{len(chaines)}I", *decalages) + donnees
    rien = 0xFFFFFFFF
    attributs = [(1, 4, 0x03, 4), (2, rien, 0x10, version_code), (3, 5, 0x03, 5)]
    element = struct.pack("<HHIIIIIHHHHHH", 0x0102, 16, 36 + 20 * len(attributs), 1, rien, rien, 0, 20, 20,
                          len(attributs), 0, 0, 0)
    for nom, brut, type_, valeur in attributs:
        element += struct.pack("<IIIHBBI", rien, nom, brut, 8, 0, type_, valeur)
    corps = pool + element
    return struct.pack("<HHI", 0x0003, 8, 8 + len(corps)) + corps


def apk(version_code=11, version="0.11.0", paquet="app.pointage.borne", remplissage=b"classes") -> bytes:
    tampon = io.BytesIO()
    with zipfile.ZipFile(tampon, "w") as z:
        z.writestr("AndroidManifest.xml", axml(paquet, version_code, version))
        z.writestr("classes.dex", remplissage)
    return tampon.getvalue()


def deposer(client, admin, contenu: bytes):
    return client.post("/api/mises-a-jour", content=contenu,
                       headers={**admin, "Content-Type": "application/vnd.android.package-archive"})


def test_lecture_du_manifeste(tmp_path):
    f = tmp_path / "a.apk"
    f.write_bytes(apk(42, "4.2"))
    assert lire_manifeste(f) == {"paquet": "app.pointage.borne", "version_code": 42, "version": "4.2"}
    f.write_bytes(b"pas un zip")
    with pytest.raises(ApkInvalide):
        lire_manifeste(f)


@pytest.mark.skipif(not glob.glob("borne-android/app/build/outputs/apk/*/*.apk"), reason="APK de la borne non compilé")
def test_lecture_d_un_vrai_apk_de_la_borne():
    m = lire_manifeste(glob.glob("borne-android/app/build/outputs/apk/*/*.apk")[0])
    assert m["paquet"] == "app.pointage.borne" and m["version_code"] >= 1 and m["version"]


def test_sans_version_publiee_la_borne_ne_fait_rien(client):
    assert client.get("/api/terminal/mise-a-jour", headers=BORNE).status_code == 204
    assert client.get("/api/terminal/mise-a-jour/apk", headers=BORNE).status_code == 404
    assert client.get("/api/terminal/mise-a-jour", headers={"X-Terminal-Key": "edmt_faux"}).status_code == 401


def test_depot_publication_et_distribution(client, admin):
    contenu = apk(11, "0.11.0")
    r = deposer(client, admin, contenu)
    assert r.status_code == 201, r.text
    v = r.json()[0]
    assert (v["version_code"], v["version"], v["taille"], v["publiee"]) == (11, "0.11.0", len(contenu), False)
    assert v["sha256"] == hashlib.sha256(contenu).hexdigest()
    assert client.get("/api/terminal/mise-a-jour", headers=BORNE).status_code == 204   # déposée, pas publiée

    assert client.post(f"/api/mises-a-jour/{v['id']}/publier", headers=admin).json()[0]["publiee"]
    annonce = client.get("/api/terminal/mise-a-jour", headers=BORNE).json()
    assert annonce == {"version_code": 11, "version": "0.11.0", "sha256": v["sha256"], "taille": len(contenu)}
    fichier = client.get("/api/terminal/mise-a-jour/apk", headers=BORNE)
    assert fichier.status_code == 200 and fichier.content == contenu

    # La borne annonce sa version : l'administration compte les bornes déjà à jour.
    client.get("/api/terminal/configuration", headers={**BORNE, "X-Terminal-Version": "android-0.11.0"})
    assert client.get("/api/mises-a-jour", headers=admin).json()[0]["nb_bornes"] == 1

    # Une nouvelle version publiée remplace la précédente ; une version publiée ne se supprime pas.
    v12 = deposer(client, admin, apk(12, "0.12.0")).json()[0]
    assert client.delete(f"/api/mises-a-jour/{v['id']}", headers=admin).status_code == 409
    liste = client.post(f"/api/mises-a-jour/{v12['id']}/publier", headers=admin).json()
    assert [x["publiee"] for x in liste] == [True, False]
    assert client.get("/api/terminal/mise-a-jour", headers=BORNE).json()["version_code"] == 12
    assert client.delete(f"/api/mises-a-jour/{v['id']}", headers=admin).status_code == 200

    client.post("/api/mises-a-jour/depublier", headers=admin)
    assert client.get("/api/terminal/mise-a-jour", headers=BORNE).status_code == 204


def test_depots_refuses(client, admin):
    assert deposer(client, admin, b"pas un apk").status_code == 400
    r = deposer(client, admin, apk(paquet="com.autre.appli"))
    assert r.status_code == 400 and "com.autre.appli" in r.json()["detail"]
    assert deposer(client, admin, apk(11)).status_code == 201
    assert deposer(client, admin, apk(11, remplissage=b"autre")).status_code == 409   # même versionCode
    assert deposer(client, admin, apk(10)).status_code == 409                           # retour en arrière
    # Aucun fichier temporaire laissé par les dépôts refusés.
    from server.app.config import DOSSIER_MISES_A_JOUR
    assert not [p for p in DOSSIER_MISES_A_JOUR.iterdir() if p.name.startswith(".depot-")]


def test_reserve_aux_administrateurs(client, admin):
    drh = jeton(client, "drh", "Drh@2026")
    assert deposer(client, drh, apk()).status_code == 403
    assert client.get("/api/mises-a-jour", headers=drh).status_code == 403
    assert client.post("/api/mises-a-jour/depublier", headers=drh).status_code == 403
