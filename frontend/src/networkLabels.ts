import { t } from "./i18n.ts";
/** Display labels only; never merge published route identities by name. */
export function railService(
  source?: string,
  code?: string,
): string | undefined {
  if (source !== "cp") return undefined;
  if (
    /^linha de (braga|guimaraes)$/i.test(
      (code ?? "").normalize("NFD").replace(/[\u0300-\u036f]/g, ""),
    )
  )
    return "Urbanos · " + code;
  return (
    {
      AP: "Alfa Pendular",
      IC: "Intercidades",
      IR: "InterRegional",
      R: "Regional",
      U: "Urbano",
    } as Record<string, string>
  )[(code ?? "").trim().toUpperCase()];
}
export function variantLabel(
  v: {
    origem?: string;
    termino?: string;
    destino?: string;
    percurso_numero?: number;
    paragens: number;
    partidas?: number;
  },
  regionalRail = false,
): string {
  const from = v.origem?.trim(),
    to = v.termino?.trim();
  const name =
    from && to
      ? from === to ? t("Circular · {0}", from) : `${from} → ${to}`
      : v.destino?.trim() || t("Destino não identificado");
  const commercial = v.destino?.trim();
  const label =
    regionalRail && from && to && commercial && commercial !== to
      ? t("{0} · Destino: {1}", name, commercial)
      : name;
  return [
    label,
    v.percurso_numero ? t("Percurso {0}", v.percurso_numero) : "",
    t("{0} paragens", v.paragens),
    v.partidas != null ? t("{0} partidas", v.partidas) : "",
  ]
    .filter(Boolean)
    .join(" · ");
}
