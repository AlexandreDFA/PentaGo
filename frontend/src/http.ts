type ErrorKind =
  | "unauthorized"
  | "forbidden"
  | "unavailable"
  | "timeout"
  | "client"
  | "network"
  | "protocol";
export class ApiError extends Error {
  public readonly kind: ErrorKind;
  public readonly status?: number;
  constructor(kind: ErrorKind, message: string, status?: number) {
    super(message);
    this.kind = kind;
    this.status = status;
  }
}

export async function api(
  url: string,
  options: RequestInit = {},
  timeoutMs = 10000,
) {
  const controller = new AbortController();
  const externalSignal = options.signal;
  const cancel = () => controller.abort();
  if (externalSignal) {
    if (externalSignal.aborted) controller.abort();
    else externalSignal.addEventListener("abort", cancel, { once: true });
  }
  const timer = window.setTimeout(() => controller.abort(), timeoutMs);
  try {
    const headers = new Headers(options.headers);
    if (!headers.has("Accept")) headers.set("Accept", "application/json");
    const r = await fetch(url, {
      credentials: "same-origin",
      ...options,
      headers,
      signal: controller.signal,
    });
    if (!r.ok) {
      let detail = "";
      try {
        const body = await r.json();
        if (body?.erro || body?.mensagem || body?.descricao)
          detail = ` (${body.erro ?? body.mensagem ?? body.descricao})`;
      } catch {}
      if (r.status === 401)
        throw new ApiError(
          "unauthorized",
          "Sessão inválida ou expirada. Inicie sessão novamente.",
          401,
        );
      if (r.status === 403)
        throw new ApiError(
          "forbidden",
          `Acesso proibido ou falha CSRF${detail}.`,
          403,
        );
      if (r.status === 502 || r.status === 503 || r.status === 504)
        throw new ApiError(
          "unavailable",
          `Não foi possível concluir o pedido (HTTP ${r.status})${detail}. Tenta novamente mais tarde.`,
          r.status,
        );
      throw new ApiError(
        "client",
        `Não foi possível concluir o pedido (${r.status})${detail}.`,
        r.status,
      );
    }
    if (r.status === 204) return null;
    const contentType = (r.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase();
    const invalidResponse = () => {
      // Do not log bodies, query parameters, session tokens or personal data.
      console.warn("PentaGo: resposta API inesperada", {path: url.split("?")[0], status: r.status, contentType});
      return new ApiError("protocol", "O servidor devolveu uma resposta inesperada. Tenta novamente.", r.status);
    };
    if (contentType !== "application/json" && !contentType.endsWith("+json")) throw invalidResponse();
    try {
      return await r.json();
    } catch (e) {
      if (e instanceof DOMException && e.name === "AbortError") throw e;
      throw invalidResponse();
    }
  } catch (e) {
    if (e instanceof ApiError) throw e;
    if (e instanceof DOMException && e.name === "AbortError") {
      if (externalSignal?.aborted) throw e;
      throw new ApiError(
        "timeout",
        "Tempo limite de comunicação excedido. Tenta novamente.",
      );
    }
    throw new ApiError(
      "network",
      "Falha temporária de comunicação com o servidor.",
    );
  } finally {
    window.clearTimeout(timer);
    externalSignal?.removeEventListener("abort", cancel);
  }
}

export async function mutation(url: string, body?: unknown) {
  const p6 = await api("/p6/csrf"),
    p7 = await api("/api/admin/csrf");
  return api(url, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      [p6.header]: p6.token,
      [p7.header]: p7.token,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

export async function sessionMutation(
  url: string,
  body?: unknown,
  method = "POST",
) {
  const csrf = await api("/p6/csrf");
  return api(url, {
    method,
    headers: { "Content-Type": "application/json", [csrf.header]: csrf.token },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}
