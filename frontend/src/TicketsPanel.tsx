import { t as translate, passengerLocale } from "./i18n";
import { ticketPresentation, ticketNeedsRefresh } from "./ticketPresentation";
import { useEffect, useState } from "react";
import { api, ApiError } from "./http";
import type { Account } from "./AccountPanel";
type Ticket = {
  id_compra: string;
  id_bilhete?: string;
  estado_compra: string;
  estado_bilhete?: string;
  valor: number;
  moeda: string;
  criado_em?: string;
  viagem?: {
    origem?: string;
    destino?: string;
    partida?: string;
    chegada?: string;
    linhas?: string[];
  };
};
export function TicketsPanel({
  account,
  focus,
  onClearFocus,
  onLogin,
  visible,
}: {
  account: Account | null;
  visible: boolean;
  focus?: string;
  onClearFocus: () => void;
  onLogin: () => void;
}) {
  const [items, setItems] = useState<Ticket[]>([]),
    [error, setError] = useState(""),
    [feedback, setFeedback] = useState(""),
    [busy, setBusy] = useState(false);
  async function refresh(signal?: AbortSignal) {
    setBusy(true);
    try {
      const data = await api(
        focus ? `/bilhetes/${encodeURIComponent(focus)}` : "/bilhetes",
        { signal },
      );
      if (signal?.aborted) return;
      setItems(focus ? [data.dados] : data.dados.compras);
      setError("");
    } catch (e) {
      if (!signal?.aborted) {
        if (
          e instanceof ApiError &&
          (e.kind === "unauthorized" || e.kind === "forbidden")
        )
          setItems([]);
        setError((e as Error).message);
      }
    } finally {
      if (!signal?.aborted) setBusy(false);
    }
  }
  useEffect(() => {
    setItems([]);
    setError("");
  }, [account?.id_conta, focus]);
  useEffect(() => {
    if (!account || !visible) return;
    const controller = new AbortController();
    void refresh(controller.signal);
    return () => controller.abort();
  }, [account?.id_conta, focus, visible]);
  useEffect(() => {
    if (
      !account ||
      !visible ||
      !items.some(ticketNeedsRefresh)
    )
      return;
    const controller = new AbortController();
    const timer = window.setTimeout(
      () => void refresh(controller.signal),
      3000,
    );
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [items, account?.id_conta, focus, visible]);
  async function resend(id: string) {
    setBusy(true);
    try {
      const csrf = await api("/bilhetes/csrf");
      await api(`/bilhetes/${encodeURIComponent(id)}/reenvio`, {
        method: "POST",
        headers: { [csrf.header]: csrf.token },
      });
      setFeedback(
        translate("Reenvio pedido. O bilhete mantém-se emitido; o email será atualizado separadamente."),
      );
      await refresh();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <section className="page-panel">
      <div className="section-heading">
        <div>
          <h1>{focus ? translate("Consultar bilhete") : translate("Os teus bilhetes")}</h1>
        </div>
        {account && (
          <button
            className="secondary"
            disabled={busy}
            onClick={() => void refresh()}
          >{translate("Atualizar")}</button>
        )}
      </div>
      {focus && (
        <button className="secondary" onClick={onClearFocus}>{translate("Ver todos os bilhetes")}</button>
      )}
      <p>{translate("Bilhetes de demonstração, sem validade comercial.")}</p>
      {!account ? (
        <div className="empty-state">
          <h2>{translate("Os teus bilhetes, num só lugar")}</h2>
          <p>{translate("Inicia sessão na tua conta para consultar os bilhetes que te pertencem.")}</p>
          <button onClick={onLogin}>{translate("Iniciar sessão")}</button>
        </div>
      ) : busy && items.length === 0 ? (
        <p role="status">{translate("A carregar bilhetes…")}</p>
      ) : error && items.length === 0 ? (
        <div className="empty-state">
          <h2>{translate("Bilhete ou carteira indisponível")}</h2>
          <p>{translate(error)}</p>
        </div>
      ) : items.length === 0 ? (
        <div className="empty-state">
          <h2>{translate("Ainda não tens bilhetes")}</h2>
          <p>{translate("Pesquisa um percurso e escolhe uma alternativa para consultar o preço e adquirir um bilhete simulado.")}</p>
        </div>
      ) : (
        <div className="ticket-grid">
          {items.map((t) => (
            <article className="ticket-card" key={t.id_compra}>
              <span className="status-badge">{translate("Bilhete: ")}{ticketPresentation(t.estado_bilhete).ticket}
              </span>
              <p className="hint">{translate("Email: ")}{ticketPresentation(t.estado_bilhete).email}
              </p>
              <h2>
                {new Intl.NumberFormat(passengerLocale(), {
                  style: "currency",
                  currency: t.moeda,
                }).format(Number(t.valor))}
              </h2>
              {t.viagem && (
                <>
                  <h3>
                    {t.viagem.origem || translate("Origem")} →{" "}
                    {t.viagem.destino || translate("Destino")}
                  </h3>
                  {t.viagem.linhas?.length ? (
                    <p>{t.viagem.linhas.join(" · ")}</p>
                  ) : null}
                  {t.viagem.partida && (
                    <p>{translate("Partida:")}{" "}
                      {new Date(t.viagem.partida).toLocaleString(passengerLocale(), {
                        year: "numeric",
                        month: "2-digit",
                        day: "2-digit",
                        hour: "2-digit",
                        minute: "2-digit",
                        timeZone: "Europe/Lisbon",
                      })}
                    </p>
                  )}
                  {t.viagem.chegada && (
                    <p>{translate("Chegada:")}{" "}
                      {new Date(t.viagem.chegada).toLocaleString(passengerLocale(), {
                        year: "numeric",
                        month: "2-digit",
                        day: "2-digit",
                        hour: "2-digit",
                        minute: "2-digit",
                        timeZone: "Europe/Lisbon",
                      })}
                    </p>
                  )}
                </>
              )}
              {t.criado_em && (
                <p className="hint">{translate("Compra:")}{" "}
                  {new Date(t.criado_em).toLocaleString(passengerLocale(), {
                    year: "numeric",
                    month: "2-digit",
                    day: "2-digit",
                    hour: "2-digit",
                    minute: "2-digit",
                    timeZone: "Europe/Lisbon",
                  })}
                </p>
              )}
              {t.id_bilhete && (
                <div className="button-row">
                  <a
                    className="button"
                    href={`/bilhetes/${encodeURIComponent(t.id_bilhete)}/pdf`}
                  >{translate("Descarregar PDF e QR")}</a>
                  <button
                    className="secondary"
                    disabled={busy}
                    onClick={() => void resend(t.id_bilhete!)}
                  >{translate("Reenviar email")}</button>
                </div>
              )}
            </article>
          ))}
        </div>
      )}
      {feedback && <p role="status">{translate(feedback)}</p>}
      {error && items.length > 0 && (
        <p role="status" className="notice error">
          {translate(error)}
        </p>
      )}
    </section>
  );
}
