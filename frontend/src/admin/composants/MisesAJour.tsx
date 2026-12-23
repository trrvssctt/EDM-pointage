/** Mises à jour des bornes Android : dépôt d'un APK, publication, suivi des bornes à jour. */
import { useRef } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { PauseCircle, Rocket, Trash2, Upload } from "lucide-react";
import { api } from "../api";
import { useTerminaux } from "../donnees";
import type { VersionBorne } from "../types";
import { Bouton, Carte, Cellule, Encart, Ligne, MessageErreur, Pastille, Tableau, useNotifier } from "./ui";
import { lireDate } from "../../commun/format";

const taille = (o: number) => `${(o / 1024 / 1024).toFixed(1)} Mo`;

export function MisesAJourBornes() {
  const client = useQueryClient();
  const notifier = useNotifier();
  const champ = useRef<HTMLInputElement>(null);
  const terminaux = useTerminaux();
  const versions = useQuery({ queryKey: ["mises-a-jour"], queryFn: () => api.get<VersionBorne[]>("/api/mises-a-jour") });
  const succes = (texte: string) => (liste: VersionBorne[]) => { client.setQueryData(["mises-a-jour"], liste); notifier(texte); };
  const deposer = useMutation({
    mutationFn: (f: File) => api.envoyerFichier<VersionBorne[]>("/api/mises-a-jour",
      f.type ? f : new Blob([f], { type: "application/vnd.android.package-archive" })),
    onSuccess: succes("APK déposé. Publiez-le pour que les bornes l’installent."),
    onError: (e) => notifier(e.message, "danger"),
  });
  const publier = useMutation({
    mutationFn: (id: number) => api.post<VersionBorne[]>(`/api/mises-a-jour/${id}/publier`),
    onSuccess: succes("Version publiée : chaque borne l’installera dans les prochaines heures, hors pointage."),
    onError: (e) => notifier(e.message, "danger"),
  });
  const suspendre = useMutation({
    mutationFn: () => api.post<VersionBorne[]>("/api/mises-a-jour/depublier"),
    onSuccess: succes("Distribution suspendue"),
  });
  const supprimer = useMutation({
    mutationFn: (id: number) => api.delete<VersionBorne[]>(`/api/mises-a-jour/${id}`),
    onSuccess: succes("Version supprimée"),
    onError: (e) => notifier(e.message, "danger"),
  });
  const bornesAndroid = terminaux.data?.filter((t) => t.type === "BORNE" && t.actif && t.version?.startsWith("android-")).length ?? 0;
  const publiee = versions.data?.find((v) => v.publiee);

  return (
    <Carte titre="Mises à jour des bornes Android"
      sousTitre={publiee ? `Version publiée : ${publiee.version} · ${publiee.nb_bornes} borne${publiee.nb_bornes > 1 ? "s" : ""} sur ${bornesAndroid} à jour`
        : "Aucune version publiée : les bornes gardent leur version actuelle"}
      action={<>
        <input ref={champ} type="file" accept=".apk,application/vnd.android.package-archive" className="sr-only"
          onChange={(e) => { const f = e.target.files?.[0]; if (f) deposer.mutate(f); e.target.value = ""; }} />
        <Bouton grand icone={Upload} chargement={deposer.isPending} onClick={() => champ.current?.click()}>
          {deposer.isPending ? "Envoi de l’APK…" : "Déposer un APK"}</Bouton>
      </>}>
      {versions.error ? <MessageErreur erreur={versions.error} /> : (
        <Tableau largeurMin={640} chargement={versions.isLoading} vide={versions.data?.length === 0}
          entetes={["Version", "Déposée le", <span className="block text-right">Taille</span>, <span className="block text-right">Bornes</span>, "État", ""]}>
          {versions.data?.map((v) => (
            <Ligne key={v.id}>
              <Cellule className="whitespace-nowrap font-semibold">{v.version} <span className="font-mono text-xs font-normal text-encre-douce">({v.version_code})</span></Cellule>
              <Cellule className="whitespace-nowrap">{lireDate(v.deposee_le).toLocaleDateString("fr-FR")} · {v.deposee_par}</Cellule>
              <Cellule className="text-right">{taille(v.taille)}</Cellule>
              <Cellule className="text-right">{v.nb_bornes}</Cellule>
              <Cellule>{v.publiee ? <Pastille ton="succes">Publiée</Pastille> : <span className="text-encre-douce">Déposée</span>}</Cellule>
              <Cellule className="whitespace-nowrap text-right">
                {v.publiee
                  ? <Bouton icone={PauseCircle} chargement={suspendre.isPending} onClick={() => suspendre.mutate()}>Suspendre</Bouton>
                  : <span className="inline-flex gap-2">
                      <Bouton variante="primaire" icone={Rocket} chargement={publier.isPending && publier.variables === v.id}
                        onClick={() => confirm(`Publier la version ${v.version} ? Toutes les bornes Android l’installeront automatiquement.`) && publier.mutate(v.id)}>Publier</Bouton>
                      <Bouton icone={Trash2} aria-label={`Supprimer la version ${v.version}`}
                        onClick={() => confirm(`Supprimer la version ${v.version} ?`) && supprimer.mutate(v.id)} />
                    </span>}
              </Cellule>
            </Ligne>
          ))}
        </Tableau>
      )}
      <div className="mt-4"><Encart icone={Rocket}>L’APK doit être signé avec la clé des bornes et porter un numéro de version (versionCode) supérieur au précédent. Les bornes l’installent d’elles-mêmes, quand personne ne pointe, puis redémarrent.</Encart></div>
    </Carte>
  );
}
