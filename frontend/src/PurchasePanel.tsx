import { t, passengerLocale } from "./i18n";
import { ticketPresentation } from "./ticketPresentation";
import { useEffect, useRef, useState } from "react";
import { api, ApiError } from "./http";
import type { Account } from "./AccountPanel";
import type { Journey } from "./journeyTypes";

type Estimate = {
  preco_estimado: number | null;
  moeda: string | null;
  preco_tipo: string;
  mensagem: string;
};
type PurchaseStatus = {
  id_compra: string;
  estado_compra: string;
  valor?: string;
  moeda?: string;
  id_bilhete?: string | null;
  estado_bilhete?: string | null;
  tentativas?: number;
};
const money = (value: number, currency: string) =>
  new Intl.NumberFormat(passengerLocale(), { style: "currency", currency }).format(value);

/** P8: explicit confirmation, server-computed price and no real payment. */
export function PurchasePanel({
  journey,
  account,
  onLogin,
}: {
  journey: Journey | null;
  account: Account | null;
  onLogin: () => void;
}) {
  const [estimate, setEstimate] = useState<Estimate | null>(null),
    [status, setStatus] = useState<PurchaseStatus | null>(null);
  const [accepted, setAccepted] = useState(false);
  const [message, setMessage] = useState(""),
    [busy, setBusy] = useState(false),
    [estimating, setEstimating] = useState(false);
  const mounted = useRef(true);
  const sequence = useRef(0),
    polling = useRef<number | undefined>(undefined);
  const purchaseIntent = useRef<string | null>(null);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      window.clearTimeout(polling.current);
    };
  }, []);
  async function loadEstimate(target: Journey, signal?: AbortSignal) {
    const id = ++sequence.current;
    setEstimating(true);
    setEstimate(null);
    setMessage("");
    setStatus(null);
    try {
      const data = await api(
        "/bilhetes/estimativa",
        {
          method: "POST",
          signal,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            id_pedido: crypto.randomUUID(),
            percurso: synthetic(target),
          }),
        },
        20000,
      );
      if (id === sequence.current && !signal?.aborted)
        setEstimate(data.dados as Estimate);
    } catch (e) {
      if (id === sequence.current && !signal?.aborted)
        setMessage(
          e instanceof ApiError && e.kind === "unauthorized"
            ? t("Não foi possível consultar o preço. Tenta novamente.")
            : e instanceof ApiError && e.kind === "unavailable"
              ? t("Não foi possível confirmar o preço. Tenta novamente ou procura outra viagem.")
              : t("Não foi possível consultar o preço. Tenta novamente."),
        );
    } finally {
      if (id === sequence.current && !signal?.aborted) setEstimating(false);
    }
  }

  useEffect(() => {
    purchaseIntent.current = null;
    setAccepted(false);
    window.clearInterval(polling.current);
    if (!journey) {
      sequence.current++;
      setEstimate(null);
      setStatus(null);
      setMessage("");
      setEstimating(false);
      return;
    }
    setEstimate(null);
    setStatus(null);
    setMessage("");
    const controller = new AbortController();
    const timer = window.setTimeout(
      () => void loadEstimate(journey, controller.signal),
      180,
    );
    setEstimating(true);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      sequence.current++;
      window.clearInterval(polling.current);
    };
  }, [journey?.id_percurso, account?.id_conta]);

  async function buy() {
    if (
      !account ||
      !journey ||
      !estimate ||
      estimate.preco_estimado === null ||
      busy ||
      accepted
    )
      return;
    setBusy(true);
    setMessage("");
    const purchase = purchaseIntent.current ?? crypto.randomUUID();
    purchaseIntent.current = purchase;
    try {
      const csrf = await api("/bilhetes/csrf");
      await api("/bilhetes", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          [csrf.header]: csrf.token,
        },
        body: JSON.stringify({
          id_pedido: crypto.randomUUID(),
          id_compra: purchase,
          percurso: synthetic(journey),
          preco_estimado: estimate.preco_estimado,
          pagamento_confirmado: true,
        }),
      });
      if (!mounted.current) return;
      setAccepted(true);
      setMessage(
        t("Pedido registado. A consultar a confirmação do pagamento e do bilhete."),
      );
      window.clearInterval(polling.current);
      const started = Date.now();
      async function poll() {
        if (!mounted.current) return;
        try {
          const result = await api(`/bilhetes/${encodeURIComponent(purchase)}`);
          if (!mounted.current) return;
          const current = result.dados as PurchaseStatus;
          setStatus(current);
          if (current.estado_compra === "RECUSADO") {
            setMessage(t("Pagamento simulado recusado."));
            return;
          }
          if (
            current.estado_bilhete === "ENVIADO" ||
            current.estado_bilhete === "ENVIO_FALHADO"
          ) {
            setMessage(
              current.estado_bilhete === "ENVIADO"
                ? t("Bilhete emitido. Email enviado para a caixa de testes.")
                : t("Não foi possível enviar o email. Podes pedir o reenvio."),
            );
            return;
          }
        } catch {
          if (!mounted.current) return;
        }
        if (Date.now() - started < 90000)
          polling.current = window.setTimeout(poll, 2500);
        else
          setMessage(
            t("O pedido continua registado. Consulta o estado na carteira de bilhetes."),
          );
      }
      void poll();
    } catch (e) {
      if (!mounted.current) return;
      if (e instanceof ApiError && e.status === 409) {
        await loadEstimate(journey);
        setMessage(
          t("O preço ou o percurso mudou. Revê a estimativa e confirma novamente."),
        );
      } else setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function resend() {
    if (!status?.id_bilhete) return;
    setBusy(true);
    setMessage("");
    try {
      const csrf = await api("/bilhetes/csrf");
      await api(`/bilhetes/${encodeURIComponent(status.id_bilhete)}/reenvio`, {
        method: "POST",
        headers: { [csrf.header]: csrf.token },
      });
      setMessage(
        t("Reenvio pedido. O bilhete mantém-se emitido; consulta o estado do email na carteira."),
      );
    } catch (e) {
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  if (!journey) return null;
  return (
    <section className="purchase-panel" aria-label={t("Bilhete digital")}>
      <h2>{t("Bilhete digital")}</h2>

      {estimating && <p role="status">{t("A consultar preço…")}</p>}
      {!estimate && !estimating && !status && !accepted && message && (
        <button type="button" onClick={() => void loadEstimate(journey)}>{t("Tentar novamente")}</button>
      )}
      {estimate && (
        <>
          <p>
            <strong className="ticket-price">
              {estimate.preco_estimado === null
                ? t("Preço indisponível")
                : money(estimate.preco_estimado, estimate.moeda ?? "EUR")}
            </strong>{" "}
            <span className="hint">
              {estimate.preco_estimado === null ? "" : t("Preço indicativo")}
            </span>
          </p>
          {estimate.preco_estimado === null && (
            <p role="status">{t("Não é possível comprar um bilhete para esta viagem.")}</p>
          )}
        </>
      )}
      {estimate?.preco_estimado !== null &&
        estimate?.preco_estimado !== undefined &&
        !status &&
        !accepted && (
          <button
            disabled={busy}
            onClick={() => (account ? void buy() : onLogin())}
          >
            {!account
              ? t("Iniciar sessão para comprar")
              : busy
                ? t("A processar compra...")
                : t("Confirmar compra simulada")}
          </button>
        )}
      {status && (
        <div className="purchase-status">
          <p>{t("Compra:")}{" "}
            {status.estado_compra === "APROVADO"
              ? t("pagamento simulado aprovado")
              : status.estado_compra}
          </p>
          {status.id_bilhete && (
            <p>{t("Bilhete: ")}{ticketPresentation(status.estado_bilhete).ticket}
              <small>{t("Email: ")}{ticketPresentation(status.estado_bilhete).email}
              </small>
            </p>
          )}
        </div>
      )}
      {status?.id_bilhete && (
        <div className="button-row">
          <a
            className="button"
            href={`/bilhetes/${encodeURIComponent(status.id_bilhete)}/pdf`}
          >{t("Descarregar bilhete")}</a>
          <a href="#bilhetes">{t("Abrir carteira")}</a>
        </div>
      )}
      {status?.id_bilhete && (
        <button disabled={busy} onClick={() => void resend()}>{t("Reenviar bilhete por email")}</button>
      )}
      {message && <p role="status">{t(message)}</p>}
      <small>{t("Bilhetes e pagamentos simulados.")}</small>
    </section>
  );
}

/** Keeps only what P8 needs; the server still validates and recalculates everything. */
export function synthetic(journey: Journey) {
  return {
    id_percurso: journey.id_percurso,
    id_itinerario: journey.id_itinerario,
    versao_dados: journey.versao_dados,
    etapas: journey.etapas
      .filter((stage) => stage.modo !== "WALK")
      .map((stage) => ({
        modo: stage.modo,
        id_viagem: stage.id_viagem,
        route_id: (stage as unknown as { route_id?: string }).route_id,
        id_operador: (stage as unknown as { id_operador?: string }).id_operador,
        linha: stage.linha,
        paragem_partida: {
          name: stage.paragem_partida.name,
          id:
            (stage.paragem_partida as unknown as { id?: string }).id ??
            stage.paragem_partida.stopId,
        },
        paragem_chegada: {
          name: stage.paragem_chegada.name,
          id:
            (stage.paragem_chegada as unknown as { id?: string }).id ??
            stage.paragem_chegada.stopId,
        },
        partida: stage.partida,
        chegada: stage.chegada,
        tipo_horario: stage.tipo_horario,
      })),
  };
}
