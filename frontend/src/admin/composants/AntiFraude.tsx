/** Réglages anti-fraude des bornes Android (défi de vivacité, contrôle infrarouge), transmis à leur synchronisation. */
import { useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Crosshair, RotateCcw, Save, ScanFace } from "lucide-react";
import { api } from "../api";
import type { ReglagesAntiFraude, ReglagesAntiFraudeSortie } from "../types";
import { Bouton, CaseACocher, Carte, Champ, Encart, MessageErreur, Selection, useNotifier } from "./ui";

type Formulaire = Record<string, string>;
const CHAMPS_VIVACITE = ["duree_max_s", "ecart_requis", "amplitude_photo", "images_consecutives"] as const;
const CHAMPS_IR = ["contraste_min", "recouvrement_min", "images_conformes_min", "decalage_x", "decalage_y", "echelle"] as const;
const BOOLEENS = { retour_face: "vivacite", actif: "ir", obligatoire: "ir" } as const;

export const useAntiFraude = () =>
  useQuery({ queryKey: ["anti-fraude"], queryFn: () => api.get<ReglagesAntiFraudeSortie>("/api/anti-fraude") });

/** Valeurs enregistrées → champs texte ("" = valeur par défaut). */
function versFormulaire(r?: ReglagesAntiFraude): Formulaire {
  const f: Formulaire = {};
  for (const c of CHAMPS_VIVACITE) f[c] = r?.vivacite[c] != null ? String(r.vivacite[c]) : "";
  for (const c of CHAMPS_IR) f[c] = r?.ir[c] != null ? String(r.ir[c]) : "";
  for (const [c, p] of Object.entries(BOOLEENS)) {
    const v = (r?.[p] as unknown as Record<string, boolean | null> | undefined)?.[c];
    f[c] = v == null ? "" : v ? "oui" : "non";
  }
  return f;
}

/** Champs texte → corps de la requête : seules les valeurs choisies sont envoyées. */
function versReglages(f: Formulaire, defis: string[] | null, champs: readonly string[]) {
  const corps: { vivacite: Record<string, unknown>; ir: Record<string, unknown> } = { vivacite: {}, ir: {} };
  for (const c of champs) {
    if (f[c] === undefined || f[c] === "") continue;
    const partie = (CHAMPS_VIVACITE as readonly string[]).includes(c) ? "vivacite" : c in BOOLEENS ? BOOLEENS[c as keyof typeof BOOLEENS] : "ir";
    corps[partie][c] = c in BOOLEENS ? f[c] === "oui" : Number(f[c].replace(",", "."));
  }
  if (defis) corps.vivacite.defis = defis;
  return corps;
}

const ouiNon = (defaut: unknown) => [
  { valeur: "", libelle: `Par défaut (${defaut ? "oui" : "non"})` }, { valeur: "oui", libelle: "Oui" }, { valeur: "non", libelle: "Non" },
];

/** Réglages communs à toutes les bornes (page Paramètres). */
export function ReglagesAntiFraudeCarte() {
  const reglages = useAntiFraude();
  const client = useQueryClient();
  const notifier = useNotifier();
  const [f, setF] = useState<Formulaire | null>(null);
  const [defis, setDefis] = useState<string[] | null>(null);
  useEffect(() => {
    if (reglages.data && !f) { setF(versFormulaire(reglages.data.communs)); setDefis(reglages.data.communs.vivacite.defis); }
  }, [reglages.data, f]);
  const enregistrer = useMutation({
    mutationFn: (corps: unknown) => api.put<ReglagesAntiFraudeSortie>("/api/anti-fraude", corps),
    onSuccess: (r) => { client.setQueryData(["anti-fraude"], r); setF(versFormulaire(r.communs)); setDefis(r.communs.vivacite.defis);
      notifier("Réglages enregistrés. Les bornes les appliqueront à leur prochaine synchronisation."); },
  });
  if (reglages.error) return <Carte titre="Anti-fraude des bornes"><MessageErreur erreur={reglages.error} /></Carte>;
  if (!f || !reglages.data) return null;
  const d = reglages.data.defauts;
  const champ = (c: string, libelle: string, aide: string, defaut: unknown) => (
    <Champ libelle={libelle} inputMode="decimal" placeholder={`Par défaut : ${defaut}`} value={f[c]} aide={aide}
      onChange={(e) => setF({ ...f, [c]: e.target.value })} />
  );
  const tousDefis = (defis ?? (d.vivacite.defis as string[]));
  const basculerDefi = (x: string, coche: boolean) => {
    const suivant = coche ? [...new Set([...tousDefis, x])] : tousDefis.filter((y) => y !== x);
    if (suivant.length) setDefis(suivant);
  };
  const tout = [...CHAMPS_VIVACITE, ...CHAMPS_IR.slice(0, 3), ...Object.keys(BOOLEENS)];

  return (
    <Carte titre="Anti-fraude des bornes" sousTitre="Défi de vivacité et contrôle infrarouge des bornes Android. Champ vide : valeur par défaut de la borne.">
      <h3 className="mb-3 text-[15px] font-semibold">Défi de vivacité</h3>
      <div className="mb-4 flex flex-wrap gap-6">
        <CaseACocher libelle="Tourner la tête" coche={tousDefis.includes("tourner")} onChange={(c) => basculerDefi("tourner", c)} />
        <CaseACocher libelle="Cligner des yeux" coche={tousDefis.includes("cligner")} onChange={(c) => basculerDefi("cligner", c)} />
      </div>
      <div className="grid gap-4 sm:grid-cols-2">
        {champ("duree_max_s", "Durée maximale du défi (s)", "De 3 à 30 s.", d.vivacite.duree_max_s)}
        {champ("ecart_requis", "Amplitude de rotation exigée", "De 0,05 à 0,4 : plus haut, plus exigeant.", d.vivacite.ecart_requis)}
        {champ("amplitude_photo", "Seuil « visage rigide »", "En dessous, le visage est signalé comme photo ou écran (0 à 0,3).", d.vivacite.amplitude_photo)}
        {champ("images_consecutives", "Images où la pose est tenue", "De 1 à 15.", d.vivacite.images_consecutives)}
        <Selection libelle="Retour face à la caméra" value={f.retour_face} options={ouiNon(d.vivacite.retour_face)}
          onChange={(e) => setF({ ...f, retour_face: e.target.value })} />
      </div>
      <h3 className="mb-3 mt-6 text-[15px] font-semibold">Contrôle infrarouge</h3>
      <div className="grid gap-4 sm:grid-cols-2">
        <Selection libelle="Contrôle actif" value={f.actif} options={ouiNon(d.ir.actif)} onChange={(e) => setF({ ...f, actif: e.target.value })} />
        <Selection libelle="Refuser si la caméra IR ne répond pas" value={f.obligatoire} options={ouiNon(d.ir.obligatoire)}
          onChange={(e) => setF({ ...f, obligatoire: e.target.value })} />
        {champ("contraste_min", "Contraste minimal du visage en IR", "De 0 à 128 : en dessous, surface plate (photo).", d.ir.contraste_min)}
        {champ("recouvrement_min", "Recouvrement minimal RGB / IR", "De 0 à 1.", d.ir.recouvrement_min)}
        {champ("images_conformes_min", "Images IR conformes exigées", "De 1 à 30, pendant le défi.", d.ir.images_conformes_min)}
      </div>
      <div className="mt-4"><Encart icone={ScanFace}>Activez « Refuser si la caméra IR ne répond pas » seulement après avoir vérifié la caméra infrarouge sur chaque borne : sinon plus aucun pointage n’y serait accepté.</Encart></div>
      {enregistrer.error && <div className="mt-4"><MessageErreur erreur={enregistrer.error} /></div>}
      <div className="mt-4 flex flex-wrap justify-end gap-2">
        <Bouton icone={RotateCcw} onClick={() => { setF(versFormulaire()); setDefis(null); }}>Valeurs par défaut</Bouton>
        <Bouton variante="primaire" icone={Save} chargement={enregistrer.isPending}
          onClick={() => enregistrer.mutate(versReglages(f, defis, tout))}>Enregistrer l’anti-fraude</Bouton>
      </div>
    </Carte>
  );
}

/** Calibration infrarouge propre à une borne (page Sites et terminaux). */
export function CalibrationIR({ terminalId }: { terminalId: number }) {
  const reglages = useAntiFraude();
  const client = useQueryClient();
  const notifier = useNotifier();
  const enregistre = reglages.data?.terminaux[String(terminalId)];
  const [f, setF] = useState<Formulaire>(versFormulaire(enregistre));
  useEffect(() => setF(versFormulaire(enregistre)), [enregistre, terminalId]);
  const enregistrer = useMutation({
    mutationFn: (corps: unknown) => api.put<ReglagesAntiFraudeSortie>(`/api/anti-fraude/terminaux/${terminalId}`, corps),
    onSuccess: (r) => { client.setQueryData(["anti-fraude"], r); notifier("Calibration enregistrée. La borne l’appliquera à sa prochaine synchronisation."); },
  });
  if (!reglages.data) return null;
  const communs = reglages.data.communs.ir.obligatoire ?? reglages.data.defauts.ir.obligatoire;
  const champ = (c: string, libelle: string, defaut: string) => (
    <Champ libelle={libelle} inputMode="decimal" placeholder={defaut} value={f[c]} onChange={(e) => setF({ ...f, [c]: e.target.value })} />
  );
  return (
    <div className="mt-5 border-t border-bord pt-4">
      <h3 className="mb-1 flex items-center gap-2 text-[15px] font-semibold"><Crosshair size={17} /> Calibration infrarouge</h3>
      <p className="mb-3 text-[13px] text-encre-douce">Décalage entre les caméras couleur et infrarouge de cette borne, relevé lors de l’installation (en proportion de l’image).</p>
      <div className="grid grid-cols-3 gap-2">
        {champ("decalage_x", "Décalage X", "0")}
        {champ("decalage_y", "Décalage Y", "0")}
        {champ("echelle", "Échelle", "1")}
      </div>
      <Selection className="mt-3" libelle="Refuser si la caméra IR ne répond pas" value={f.obligatoire}
        options={[{ valeur: "", libelle: `Réglage commun (${communs ? "oui" : "non"})` }, { valeur: "oui", libelle: "Oui" }, { valeur: "non", libelle: "Non" }]}
        onChange={(e) => setF({ ...f, obligatoire: e.target.value })} />
      {enregistrer.error && <div className="mt-3"><MessageErreur erreur={enregistrer.error} /></div>}
      <div className="mt-3 grid gap-2 sm:grid-cols-2">
        <Bouton icone={RotateCcw} disabled={!enregistre} onClick={() => enregistrer.mutate({})}>Réglages communs</Bouton>
        <Bouton icone={Save} chargement={enregistrer.isPending}
          onClick={() => enregistrer.mutate(versReglages(f, null, ["decalage_x", "decalage_y", "echelle", "obligatoire"]))}>Enregistrer</Bouton>
      </div>
    </div>
  );
}
