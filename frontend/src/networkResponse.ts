export const NETWORK_NOT_PUBLISHED =
  "A rede de transportes ainda não foi publicada.";

type ResponseLike =
  | {
      estado?: string;
      codigo?: string;
      mensagem?: string;
      descricao?: string;
      dados?: Record<string, unknown>;
    }
  | null
  | undefined;

/** Translate P2 error envelopes into a safe message; empty means the response is usable. */
export function networkFailure(response: ResponseLike): string {
  if (response?.estado !== "ERRO") return "";
  if (response.codigo === "SEM_VERSAO_VALIDA")
    return NETWORK_NOT_PUBLISHED;
  return (
    response.mensagem ||
    response.descricao ||
    "Não foi possível consultar a rede de transportes."
  );
}

export function responseArray<T>(response: ResponseLike, key: string): T[] {
  const value = response?.dados?.[key];
  return Array.isArray(value) ? (value as T[]) : [];
}

export function responseObject<T extends object>(
  response: ResponseLike,
): T | null {
  const data = response?.dados;
  if (!data || typeof data !== "object" || Array.isArray(data)) return null;
  return Object.keys(data).length ? (data as T) : null;
}
