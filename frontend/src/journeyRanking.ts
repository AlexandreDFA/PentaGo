import type { Journey } from "./journeyTypes";
export type Sort = "arrival" | "duration" | "walking" | "transfers" | "price";
export type Quote = { state: "known"; amount: number; currency: string } | {state: "unknown" | "error"};
export type Quotes = Record<string, Quote>;
export const sortLabels: Record<Sort, string> = {arrival: "Chegar mais cedo", duration: "Menor duração", walking: "Andar menos a pé", transfers: "Menos transbordos", price: "Menor preço conhecido"};
const finite = (x: number | null | undefined) => typeof x === "number" && Number.isFinite(x) && x >= 0 ? x : Infinity;
export const hasTransit = (j: Journey) => j.etapas.some(s => s.modo !== "WALK");
export function metric(j: Journey, sort: Sort, quotes: Quotes): number {
  if (sort === "arrival") return finite(Date.parse(j.hora_chegada));
  if (sort === "duration") return finite(j.duracao_segundos);
  if (sort === "walking") return finite(j.distancia_pe);
  if (sort === "transfers") return finite(j.numero_transbordos);
  const q = quotes[j.id_percurso];
  return hasTransit(j) && q?.state === "known" && q.currency === "EUR" ? finite(q.amount) : Infinity;
}
export function rankJourneys(journeys: readonly Journey[], sort: Sort, quotes: Quotes): Journey[] {
  return [...journeys].sort((a,b) => (metric(a,sort,quotes) - metric(b,sort,quotes)) || (metric(a,"arrival",quotes) - metric(b,"arrival",quotes)) || (metric(a,"duration",quotes) - metric(b,"duration",quotes)));
}
export function leadingJourney(journeys: readonly Journey[], sort: Sort, quotes: Quotes): string | undefined {
  const first = rankJourneys(journeys, sort, quotes)[0];
  return first && Number.isFinite(metric(first,sort,quotes)) ? first.id_percurso : undefined;
}
export function parseQuote(value: unknown): Quote {
  if (!value || typeof value !== "object") return {state:"unknown"};
  const row = value as Record<string, unknown>;
  const amount = row.preco_estimado;
  if (typeof amount !== "number" || !Number.isFinite(amount) || amount < 0 || typeof row.moeda !== "string" || !/^[A-Z]{3}$/.test(row.moeda)) return {state:"unknown"};
  return {state:"known", amount, currency:row.moeda};
}

/** Do not re-request completed quotes when the passenger returns to the list. */
export function pendingQuotes(journeys: readonly Journey[], quotes: Quotes): Journey[] {
  const seen = new Set<string>();
  return journeys.filter(j => {
    if (!hasTransit(j) || quotes[j.id_percurso] || seen.has(j.id_percurso)) return false;
    seen.add(j.id_percurso);
    return true;
  });
}

/** Never overlap requests from the same comparison or publish cancelled results. */
export async function collectQuotes(
  journeys: readonly Journey[], signal: AbortSignal,
  request: (journey: Journey, signal: AbortSignal) => Promise<Quote>,
  remember: (id: string, quote: Quote) => void,
  stopOnError: (error: unknown) => boolean,
): Promise<void> {
  for (const j of journeys) {
    if (signal.aborted) return;
    try {
      const quote = await request(j, signal);
      if (signal.aborted) return;
      remember(j.id_percurso, quote);
    } catch (e) {
      if (signal.aborted) return;
      remember(j.id_percurso, {state:"error"});
      if (stopOnError(e)) return;
    }
  }
}
