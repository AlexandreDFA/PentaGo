import { t, passengerLocale } from "./i18n";
import { useEffect, useState } from "react";
import type { Journey } from "./journeyTypes";
import { api } from "./http";
import { matchesNotice } from "./serviceNotices";
type Notice = {
  id_aviso: string;
  id_linha?: string;
  feed_id?: string;
  route_id?: string;
  motivo: string;
  efeito: string;
  linha?: string;
  data_servico?: string;
  fonte: string;
  tipo_dado: string;
  id_viagem?: string;
  hora_inicio?: string;
  horario_fixo?: boolean;
  paragens_inoperacionais?: string[];
  observado_em?: string;
  expira_em?: string;
};
type ServiceData = {
  estado: string;
  mensagem: string;
  atualizado_em: string | null;
  desatualizado: boolean;
  expirado: boolean;
  itens: Notice[];
  fontes_cobertas?: string[];
};
export function ServicePanel({line, date, dataset}: {line?: string; date?: string; dataset?: string} = {}) {
  const [kind, setKind] = useState("AVISOS"),
    [data, setData] = useState<ServiceData | null>(null),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  async function refresh(signal: AbortSignal) {
    if (document.visibilityState !== "visible") return;
    setBusy(true);
    try {
      const response = await api("/api/p5/consultas", {
        method: "POST",
        signal,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ tipo_consulta: kind, ...(dataset ? {versao_dados: dataset} : {}) }),
      });
      if (signal.aborted) return;
      setData(response);
      setError("");
    } catch (e) {
      if (!signal.aborted) setError((e as Error).message);
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }
  useEffect(() => {
    const controller = new AbortController();
    let timer: number | undefined;
    async function tick() {
      await refresh(controller.signal);
      if (!controller.signal.aborted) timer = window.setTimeout(tick, 30000);
    }
    void tick();
    return () => { controller.abort(); window.clearTimeout(timer); };
  }, [kind, dataset]);
  const items = data?.itens.filter(n => !line || (n.id_linha === line && (!date || n.data_servico === date.replaceAll("-", "")))) ?? [];
  return (
    <section aria-label={t("Informação de serviço")}>
      {!line && <><h2>{t("Informação de serviço")}</h2><p>{t("Avisos, atrasos e alterações ao serviço.")}</p></>}
      <label>{t("Consulta")}<select value={kind} onChange={(e) => setKind(e.target.value)}>
          <option value="AVISOS">{t("Avisos e atrasos")}</option>
          <option value="INDISPONIBILIDADES">{t("Viagens e paragens indisponíveis")}</option>
        </select>
      </label>
      {busy && <p role="status">{t("A atualizar informação de serviço…")}</p>}
      {error && <p role="status">{t(error)}</p>}
      {data && (
        <>
          {data.expirado && <p>{t("Informação dinâmica indisponível neste momento.")}</p>}
          <p className="hint">{t("Última atualização:")}{" "}
            {data.atualizado_em
              ? new Date(data.atualizado_em).toLocaleString(passengerLocale(), {year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",timeZone:"Europe/Lisbon"})
              : t("indisponível")}
            {data.expirado ? " · desatualizada" : ""}
            {!data.expirado && data.desatualizado ? t(" · possivelmente desatualizado") : ""}
            {!data.expirado && t(" · cobertura parcial")}
          </p>
          {!data.expirado && items.length === 0 && <p className="hint">{line ? t("Sem ocorrências comunicadas para esta linha.") : t("Sem ocorrências comunicadas para os serviços monitorizados.")}</p>}
          {items.length > 0 && (
            <ul>
              {items.map((n) => (
                <li key={n.id_aviso}>
                  <strong>
                    {n.linha ? t("Linha ") + n.linha + ": " : ""}
                    {t(n.motivo)}
                  </strong>
                  {n.data_servico && (
                    <p>{t("Data de serviço: ")}{n.data_servico.slice(0, 4)}-
                      {n.data_servico.slice(4, 6)}-{n.data_servico.slice(6, 8)}
                    </p>
                  )}
                  <p className="hint">
                    {n.fonte}{t(" · observação em tempo quase real")}</p>
                  <details>
                    <summary>{t("Detalhes da ocorrência")}</summary>
                    <p>{t("Efeito: ")}{t(n.efeito)}{t(". Viagem:")}{" "}
                      {n.id_viagem ?? t("não identificada")}.
                    </p>
                    {n.paragens_inoperacionais?.length ? (
                      <p>{t("Paragens não servidas (referências do operador):")}{" "}
                        {n.paragens_inoperacionais.join(", ")}
                      </p>
                    ) : null}
                    <p>{t("Observado:")}{" "}
                      {n.observado_em
                        ? new Date(n.observado_em).toLocaleString(passengerLocale(), {year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",timeZone:"Europe/Lisbon"})
                        : "desconhecido"}{" "}{t("· Válido até:")}{" "}
                      {n.expira_em
                        ? new Date(n.expira_em).toLocaleString(passengerLocale(), {year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",timeZone:"Europe/Lisbon"})
                        : "desconhecido"}
                    </p>
                    <a href="#viagens">{t("Procurar outra viagem ↗")}</a>
                  </details>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </section>
  );
}

/** Only show events matching the selected transit trip and service date. */
export function JourneyNotices({journey}: {journey: Journey}) {
  const [data, setData] = useState<ServiceData | null>(null);
  useEffect(() => {
    const controller = new AbortController(); let timer: number | undefined;
    async function tick() {
      try {
        if (document.visibilityState === "visible") {
          const response = await api("/api/p5/consultas", {method: "POST", signal: controller.signal, headers: {"Content-Type":"application/json"}, body: JSON.stringify({tipo_consulta:"AVISOS", versao_dados:journey.versao_dados})});
          if (!controller.signal.aborted) setData(response);
        }
      } catch { if (!controller.signal.aborted) setData(null); }
      if (!controller.signal.aborted) timer = window.setTimeout(tick, 30000);
    }
    void tick(); return () => {controller.abort(); window.clearTimeout(timer);};
  }, [journey.id_percurso, journey.versao_dados]);
  const items = data && !data.expirado ? data.itens.filter(n => n.id_viagem && n.data_servico && journey.etapas.some(s => matchesNotice(s.id_viagem, n) && (!n.id_linha || s.id_linha === n.id_linha))) : [];
  if (!items.length) return !data || data.expirado ? <details className="service-context"><summary>{t("Informação em tempo real")}</summary><small>{t("Não disponível para esta consulta.")}</small></details> : <details className="service-context"><summary>{t("Informação em tempo real")}</summary><small>{t("Sem avisos comunicados para esta viagem. Cobertura parcial.")}</small></details>;
  return <section className="journey-notices" aria-label={t("Avisos desta viagem")}><h3>{t("Avisos desta viagem")}</h3>{items.map(n => <details key={n.id_aviso}><summary>{t(n.motivo)}</summary><p>{t("Fonte: ")}{n.fonte}</p><p>{t("Observado: ")}{n.observado_em ? new Date(n.observado_em).toLocaleString(passengerLocale(),{timeZone:"Europe/Lisbon"}) : t("Não indicado")}{t(". Válido até: ")}{n.expira_em ? new Date(n.expira_em).toLocaleString(passengerLocale(),{timeZone:"Europe/Lisbon"}) : t("Não indicado")}.</p><a href="#viagens">{t("Procurar outra viagem")}</a></details>)}</section>;
}
