import { t } from "./i18n.ts";
export function ticketPresentation(state?: string | null) {
  const issued = ["EMITIDO", "ENVIADO", "ENVIO_FALHADO"].includes(state ?? "");
  return {
    issued,
    ticket: issued ? t("Emitido") : t(state ?? "A emitir"),
    email:
      state === "ENVIADO"
        ? t("Enviado")
        : state === "ENVIO_FALHADO"
          ? t("Não enviado")
          : t("Pendente"),
  };
}

/** Same public identifier grammar as P8; ownership is always checked by the backend. */
export function validPurchaseReference(value: unknown): value is string {
  return typeof value === "string" && /^[A-Za-z0-9_.:-]{1,80}$/.test(value);
}

/** Payment confirmation and ticket issuance can finish after the purchase HTTP request. */
export function ticketNeedsRefresh(ticket: {
  estado_compra?: string;
  estado_bilhete?: string | null;
}) {
  return ticket.estado_compra === "PENDENTE" ||
    (ticket.estado_compra === "APROVADO" &&
      (!ticket.estado_bilhete || ticket.estado_bilhete === "EMITIDO"));
}
