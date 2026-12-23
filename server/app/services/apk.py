"""Lecture du manifeste d'un APK (paquet, versionCode, versionName), sans dépendance externe.

Le fichier AndroidManifest.xml d'un APK est en XML binaire Android (AXML) : un bloc de chaînes, puis des
éléments dont les attributs renvoient à ces chaînes ou portent une valeur typée. On ne lit que l'élément
<manifest>, le premier du document.
"""
import struct
import zipfile

AXML, BLOC_CHAINES, DEBUT_ELEMENT = 0x0003, 0x0001, 0x0102
TYPE_CHAINE, TYPE_ENTIER_DEC, TYPE_ENTIER_HEX = 0x03, 0x10, 0x11
UTF8 = 0x100


class ApkInvalide(ValueError):
    pass


def lire_manifeste(chemin) -> dict:
    try:
        with zipfile.ZipFile(chemin) as z:
            donnees = z.read("AndroidManifest.xml")
    except (zipfile.BadZipFile, KeyError) as e:
        raise ApkInvalide("Ce fichier n'est pas un APK Android") from e
    try:
        return _manifeste(donnees)
    except (struct.error, IndexError) as e:
        raise ApkInvalide("Manifeste de l'APK illisible") from e


def _manifeste(d: bytes) -> dict:
    type_, _, _ = struct.unpack_from("<HHI", d, 0)
    if type_ != AXML:
        raise ApkInvalide("Manifeste de l'APK illisible")
    chaines: list[str] = []
    pos = 8
    while pos < len(d):
        type_, entete, taille = struct.unpack_from("<HHI", d, pos)
        if taille < 8:
            break
        if type_ == BLOC_CHAINES:
            chaines = _chaines(d, pos)
        elif type_ == DEBUT_ELEMENT:
            nom = struct.unpack_from("<I", d, pos + 20)[0]
            if chaines[nom] == "manifest":
                return _attributs(d, pos, chaines)
        pos += taille
    raise ApkInvalide("Élément <manifest> introuvable")


def _chaines(d: bytes, debut: int) -> list[str]:
    nombre, _, options, depart, _ = struct.unpack_from("<IIIII", d, debut + 8)
    entete = struct.unpack_from("<H", d, debut + 2)[0]
    decalages = struct.unpack_from(f"<{nombre}I", d, debut + entete)
    resultat = []
    for dec in decalages:
        p = debut + depart + dec
        if options & UTF8:
            p += 2 if d[p] & 0x80 else 1                       # longueur en caractères
            n = ((d[p] & 0x7F) << 8 | d[p + 1]) if d[p] & 0x80 else d[p]
            p += 2 if d[p] & 0x80 else 1
            resultat.append(d[p:p + n].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", d, p)[0]
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", d, p + 2)[0]
                p += 2
            resultat.append(d[p + 2:p + 2 + 2 * n].decode("utf-16-le", "replace"))
    return resultat


def _attributs(d: bytes, debut: int, chaines: list[str]) -> dict:
    entete = struct.unpack_from("<H", d, debut + 2)[0]
    depart, taille_attr, nombre = struct.unpack_from("<HHH", d, debut + 16 + 8)
    valeurs = {}
    for i in range(nombre):
        p = debut + entete + depart + i * taille_attr  # attributs après l en-tête du nœud (16 octets)
        _, nom, brut, _, _, type_val, donnee = struct.unpack_from("<IIIHBBI", d, p)
        cle = chaines[nom]
        if type_val == TYPE_CHAINE or brut != 0xFFFFFFFF:
            valeurs[cle] = chaines[brut if brut != 0xFFFFFFFF else donnee]
        elif type_val in (TYPE_ENTIER_DEC, TYPE_ENTIER_HEX):
            valeurs[cle] = donnee
    if "package" not in valeurs or "versionCode" not in valeurs:
        raise ApkInvalide("Paquet ou versionCode absent du manifeste")
    return {"paquet": valeurs["package"], "version_code": int(valeurs["versionCode"]),
            "version": str(valeurs.get("versionName", ""))}
