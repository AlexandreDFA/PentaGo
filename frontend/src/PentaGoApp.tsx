import { t, passengerLocale, setLanguage } from "./i18n";
import { useLanguage } from "./useLanguage";
import { validPurchaseReference } from "./ticketPresentation";
import { RouteFavoriteButton } from "./RouteFavoriteButton";
import { badgeColors } from "./operatorColors";
import { operatorWebsite } from "./operatorWebsite";
import { formatClock, lisbonInput } from "./timeFormat";
import { useCurrentDay } from "./useCurrentDay";
import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { MobileSheetControls, type SheetPosition } from "./MobileSheetControls";
import { useMobileViewport } from "./useMobileViewport";
import { locationBlockReason, locationFailure } from "./geolocation";
import { AdminPanel } from "./AdminPanel";
import { api, ApiError } from "./http";
import { networkFailure, responseArray } from "./networkResponse";
const JourneyMap = lazy(() =>
  import("./JourneyMap").then((m) => ({ default: m.JourneyMap })),
);
import { PlaceAutocomplete, type LocationValue } from "./PlaceAutocomplete";
import {
  TransportPanel,
  type NetworkRequest,
  type NetworkMapRoute,
} from "./TransportPanel";
import { TicketsPanel } from "./TicketsPanel";
import { JourneyNotices } from "./ServicePanel";
import type { Account } from "./AccountPanel";
import { AccountDialog } from "./AccountDialog";
import { canManageData } from "./accountNavigation";
import { PurchasePanel, synthetic } from "./PurchasePanel";
import { BrandMark, Icon } from "./Brand";
import {
  hasTransit,
  leadingJourney,
  parseQuote,
  rankJourneys,
  sortLabels,
  pendingQuotes,
  collectQuotes,
  type Sort,
  type Quotes,
} from "./journeyRanking";
import { FavoritesPanel, type Favorite } from "./FavoritesPanel";
import { type Journey, type SearchResult } from "./journeyTypes";
const pages = [
  ["viagens", "Viagens", "route"],
  ["transportes", "Rede", "bus"],
  ["bilhetes", "Bilhetes", "ticket"],
] as const;
type Page = (typeof pages)[number][0] | "dados";
const clock = formatClock;
const duration = (seconds: number) => {
  if (!Number.isFinite(seconds) || seconds < 0) return "—";
  const minutes = Math.round(seconds / 60);
  return minutes >= 60
    ? t("{0} h {1} min", Math.floor(minutes / 60), String(minutes % 60).padStart(2, "0"))
    : `${minutes} min`;
};
const railMode = (mode: string) =>
  ["RAIL", "SUBURBAN", "SUBWAY", "TRAM"].includes(mode);
const modeName = (mode: string) =>
  (
    ({
      WALK: t("A pé"),
      BUS: t("Autocarro"),
      RAIL: t("Comboio"),
      SUBURBAN: t("Comboio"),
      SUBWAY: t("Metro"),
      TRAM: t("Elétrico"),
      FERRY: t("Barco"),
    }) as Record<string, string>
  )[mode] ?? t("Transporte");
const walkingDistance = (meters: number) =>
  meters >= 1000
    ? t("{0} km a pé", (meters / 1000).toLocaleString(passengerLocale(), { maximumFractionDigits: 2 }))
    : t("{0} m a pé", Math.round(meters));
function localDateTime() {
  return lisbonInput();
}
type Connection = {
  ordem: number;
  paragem_chegada: { name?: string };
  paragem_partida: { name?: string };
  tempo_espera_min: number;
  distancia_pe_m: number | null;
  viavel: boolean | null;
};
function JourneyDetails({
  journey,
  connections,
  onLine,
}: {
  journey: Journey;
  connections: Connection[] | null;
  onLine: (line: string) => void;
}) {
  let walk = 0,
    ride = 0,
    wait = 0,
    complete = true;
  journey.etapas.forEach((s, i) => {
    const seconds = (Date.parse(s.chegada) - Date.parse(s.partida)) / 1000;
    if (!Number.isFinite(seconds) || seconds < 0) complete = false;
    else if (s.modo === "WALK") walk += seconds;
    else ride += seconds;
    if (i) {
      const gap =
        (Date.parse(s.partida) - Date.parse(journey.etapas[i - 1].chegada)) /
        1000;
      if (gap < 0 || !Number.isFinite(gap)) complete = false;
      else wait += gap;
    }
  });
  complete =
    complete && Math.abs(walk + ride + wait - journey.duracao_segundos) < 1;
  return (
    <>
      <div className="section-heading">
        <h2>{t("A tua viagem, etapa a etapa")}</h2>
        <span className="status-badge">
          {duration(journey.duracao_segundos)}
        </span>
      </div>
      <div className="duration-breakdown">
        <span>{t("A pé ")}<strong>{duration(walk)}</strong>
        </span>
        <span>{t("Espera ")}<strong>{duration(wait)}</strong>
        </span>
        <span>{t("Em transporte ")}<strong>{duration(ride)}</strong>
        </span>
      </div>
      {!complete && (
        <p className="notice">{t("A duração de algumas etapas é aproximada.")}</p>
      )}
      <ol className="journey-timeline">
        {journey.etapas.map((s) => (
          <li key={s.seq} className={s.modo === "WALK" ? "walking" : "transit"}>
            <div className="timeline-time">
              {clock(s.partida)}
              <small>{clock(s.chegada)}</small>
            </div>
            <div>
              <span
                style={
                  s.modo === "WALK"
                    ? undefined
                    : badgeColors(
                        s.fonte,
                        railMode(s.modo) ? "RAIL" : s.modo,
                        s.cor_linha,
                      )
                }
                className={
                  "route-badge " +
                  (s.modo === "WALK"
                    ? "walk-badge"
                    : railMode(s.modo)
                      ? "rail-chip"
                      : "bus-chip")
                }
              >
                <Icon
                  name={
                    s.modo === "WALK"
                      ? "walk"
                      : railMode(s.modo)
                        ? "train"
                        : s.modo === "BUS"
                          ? "bus"
                          : "route"
                  }
                />
                {modeName(s.modo)}
                {s.modo !== "WALK" && s.linha ? ` ${s.linha}` : ""}
              </span>
              <h3>
                {s.modo === "WALK" ? t("Caminha até") : t("Entra em")}{" "}
                {s.modo === "WALK"
                  ? s.paragem_chegada.name === "END"
                    ? "ao destino"
                    : (s.paragem_chegada.name ?? "ao destino")
                  : s.paragem_partida.name === "START"
                    ? t("Origem")
                    : (s.paragem_partida.name ?? t("Origem"))}
              </h3>
              {s.modo !== "WALK" && (
                <p className="stage-alight">
                  <strong>{t("Sai em")}</strong>{" "}
                  {s.paragem_chegada.name === "END"
                    ? t("Destino")
                    : (s.paragem_chegada.name ?? t("Destino"))}{" "}
                  · {clock(s.chegada)}
                </p>
              )}
              {s.modo === "WALK" && (
                <p>
                  {duration(
                    (Date.parse(s.chegada) - Date.parse(s.partida)) / 1000,
                  )}
                  {typeof s.distancia_m === "number" &&
                  Number.isFinite(s.distancia_m) &&
                  s.distancia_m >= 0
                    ? ` · ${walkingDistance(s.distancia_m)}`
                    : ""}
                </p>
              )}
              {s.nome_operador && <p>{operatorWebsite(s.website_operador)
                ? <a href={operatorWebsite(s.website_operador)} target="_blank" rel="noopener noreferrer">{s.nome_operador} ↗</a>
                : s.nome_operador}</p>}
              {s.id_linha && (
                <button
                  className="text-button"
                  onClick={() => onLine(s.id_linha!)}
                >{t("Horários desta linha ↗")}</button>
              )}
              <small>
                {s.tipo_horario === "tempo_quase_real"
                  ? t("Atualizado em tempo real")
                  : s.tipo_horario === "estimado"
                    ? t("Tempo a pé estimado")
                    : t("Horário programado")}
              </small>
            </div>
          </li>
        ))}
      </ol>
      {connections && connections.length > 0 && (
        <section className="connections">
          <h3>{t("Ligações e transbordos")}</h3>
          {connections.length === 0 ? (
            <p>{t("Percurso direto, sem transbordos.")}</p>
          ) : (
            connections.map((c) => (
              <article key={c.ordem}>
                <strong>
                  {c.paragem_chegada.name} → {c.paragem_partida.name}
                </strong>
                <p>
                  {Math.round(c.tempo_espera_min)}{t(" min de espera ·")}{" "}
                  {c.distancia_pe_m === null
                    ? t("distância pedonal desconhecida")
                    : Math.round(c.distancia_pe_m) + t(" m a pé")}
                </p>
                <small>
                  {c.viavel === null
                    ? t("Viabilidade não confirmada")
                    : c.viavel
                      ? t("Ligação prevista")
                      : t("Ligação não viável")}
                </small>
              </article>
            ))
          )}
        </section>
      )}
    </>
  );
}
export function PentaGoApp() {
  const language = useLanguage();
  const currentDay = useCurrentDay();
  const mobile = useMobileViewport();
  const [dark, setDark] = useState(() => {
    try {
      const saved = localStorage.getItem("pentago-theme");
      if (saved) return saved === "dark";
    } catch {}
    return window.matchMedia("(prefers-color-scheme: dark)").matches;
  });
  useEffect(() => {
    document.documentElement.dataset.theme = dark ? "dark" : "light";
    try {
      localStorage.setItem("pentago-theme", dark ? "dark" : "light");
    } catch {}
  }, [dark]);
  const [sheetPosition, setSheetPosition] =
    useState<SheetPosition>("collapsed");
  const [plannerCollapsed, setPlannerCollapsed] = useState(false);
  const [accountOpen, setAccountOpen] = useState(false);
  const [ticketFocus, setTicketFocus] = useState<string>();
  const [page, setPage] = useState<Page>(() =>
      location.pathname.startsWith("/admin") ? "dados" : "viagens",
    ),
    [account, setAccount] = useState<Account | null>(null);
  const [origin, setOrigin] = useState<LocationValue>({ value: "", label: "" }),
    [destination, setDestination] = useState<LocationValue>({
      value: "",
      label: "",
    });
  const [departure, setDeparture] = useState<"now" | "later">("now"),
    [date, setDate] = useState(localDateTime()),
    [transfers, setTransfers] = useState(""),
    [walking, setWalking] = useState("");
  const [original, setOriginal] = useState<SearchResult | null>(null),
    [result, setResult] = useState<SearchResult | null>(null),
    [selected, setSelected] = useState<Journey | null>(null);
  const [favoriteDraft, setFavoriteDraft] = useState(0);
  const [editingSearch, setEditingSearch] = useState(true);
  const [sort, setSort] = useState<Sort>("arrival");
  const [shownCount, setShownCount] = useState(5);
  const [quotes, setQuotes] = useState<Quotes>({});
  const [quoting, setQuoting] = useState(false);
  const quoteRun = useRef<AbortController | null>(null);
  const quotesRef = useRef<Quotes>({});
  function cancelQuotes() {
    quoteRun.current?.abort();
    quoteRun.current = null;
    setQuoting(false);
  }
  // One quote at a time; preserve completed quotes when viewing a journey.
  useEffect(() => {
    cancelQuotes();
    quotesRef.current = {};
    setQuotes({});
    setShownCount(5);
    return () => {
      quoteRun.current?.abort();
      quoteRun.current = null;
    };
  }, [result, account?.id_conta]);
  useEffect(() => {
    if (!result || selected || page !== "viagens") return;
    const pending = pendingQuotes(result.percursos, quotesRef.current);
    if (!pending.length) return;
    const controller = new AbortController();
    quoteRun.current = controller;
    setQuoting(true);
    const remember = (id: string, quote: Quotes[string]) => {
      if (controller.signal.aborted || quoteRun.current !== controller) return;
      quotesRef.current = { ...quotesRef.current, [id]: quote };
      setQuotes(quotesRef.current);
    };
    async function comparePrices() {
      try {
        await collectQuotes(
          pending,
          controller.signal,
          async (j, signal) => {
            const response = await api(
              "/bilhetes/estimativa",
              {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                signal,
                body: JSON.stringify({
                  id_pedido: crypto.randomUUID(),
                  percurso: synthetic(j),
                }),
              },
              20000,
            );
            return parseQuote(response?.dados);
          },
          remember,
          (e) =>
            e instanceof ApiError &&
            (e.kind === "unauthorized" || e.kind === "forbidden"),
        );
      } finally {
        if (quoteRun.current === controller) {
          quoteRun.current = null;
          setQuoting(false);
        }
      }
    }
    // Defer start until the current render settles (including StrictMode cleanup).
    const timer = window.setTimeout(() => void comparePrices(), 180);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      if (quoteRun.current === controller) {
        quoteRun.current = null;
        setQuoting(false);
      }
    };
  }, [result, account?.id_conta, selected, page]);
  const ranked = rankJourneys(result?.percursos ?? [], sort, quotes);
  // Preview the leading alternative without entering details or stopping price comparison.
  const mapJourney = selected ?? ranked[0] ?? null;
  const leaders = {
    arrival: leadingJourney(ranked, "arrival", quotes),
    duration: leadingJourney(ranked, "duration", quotes),
    walking: leadingJourney(ranked, "walking", quotes),
    transfers: leadingJourney(ranked, "transfers", quotes),
    price: leadingJourney(ranked, "price", quotes),
  };
  const quoteCount = Object.keys(quotes).length;
  const transitCount = ranked.filter(hasTransit).length;
  const [connections, setConnections] = useState<Connection[] | null>(null),
    [busy, setBusy] = useState(false),
    [error, setError] = useState(""),
    [dataset, setDataset] = useState<string>(),
    [sources, setSources] = useState<string[]>([]);
  const [mapVisited, setMapVisited] = useState(false);
  const [networkError, setNetworkError] = useState("");
  const [networkAttempt, setNetworkAttempt] = useState(0);
  const [pick, setPick] = useState<"origin" | "destination" | null>(null),
    [filters, setFilters] = useState(false);
  const [position, setPosition] = useState<{
    lat: number;
    lon: number;
    accuracy: number;
  } | null>(null);
  const [locating, setLocating] = useState(false),
    [locationMessage, setLocationMessage] = useState("");
  const locationSequence = useRef(0);
  function invalidateResults() {
    setEditingSearch(true);
    cancelQuotes();
    sequence.current++;
    setBusy(false);
    setOriginal(null);
    setResult(null);
    setSelected(null);
    setError("");
  }
  function clearSearch() {
    locationSequence.current++;
    setLocating(false);
    setOrigin({ value: "", label: "" });
    setDestination({ value: "", label: "" });
    setLocationMessage("");
    setPick(null);
    invalidateResults();
    setPlannerCollapsed(false);
    setSheetPosition("expanded");
    window.requestAnimationFrame(() => scrollPlannerTo());
  }
  function updateOrigin(place: LocationValue) {
    locationSequence.current++;
    setLocating(false);
    setOrigin(place);
    invalidateResults();
  }
  function updateDestination(place: LocationValue) {
    setDestination(place);
    invalidateResults();
  }
  async function namedPlace(
    lat: number,
    lon: number,
    fallback: string,
  ): Promise<LocationValue> {
    const value = `${lat.toFixed(6)},${lon.toFixed(6)}`;
    try {
      const response = await api(
        `/api/p1/geocodificacao-inversa?lat=${lat}&lon=${lon}`,
        {},
        6000,
      );
      const candidate = Array.isArray(response) ? response[0] : undefined;
      if (typeof candidate?.name === "string" && candidate.name.trim())
        return { value, label: candidate.name };
    } catch {
      /* Coordinates remain valid if geocoding is unavailable. */
    }
    return { value, label: fallback };
  }
  function locate() {
    const blocked = locationBlockReason();
    if (blocked) {
      setLocationMessage(blocked);
      return;
    }
    const id = ++locationSequence.current;
    setLocating(true);
    setLocationMessage("");
    setPick(null);
    let permission: PermissionState | undefined;
    if (navigator.permissions)
      void navigator.permissions
        .query({ name: "geolocation" })
        .then((value) => {
          permission = value.state;
        })
        .catch(() => undefined);
    navigator.geolocation.getCurrentPosition(
      async ({ coords }) => {
        if (id !== locationSequence.current) return;
        const { latitude: lat, longitude: lon, accuracy } = coords;
        setPosition({ lat, lon, accuracy });
        setSheetPosition("expanded");
        invalidateResults();
        setOrigin({
          value: `${lat.toFixed(6)},${lon.toFixed(6)}`,
          label: t("A minha localização"),
        });
        setLocating(false);
        setLocationMessage(
          accuracy > 500
            ? t("Localização aproximada. Confirma a origem no mapa.")
            : "",
        );
        const place = await namedPlace(lat, lon, t("A minha localização"));
        if (id === locationSequence.current) setOrigin(place);
      },
      (e) => {
        if (id !== locationSequence.current) return;
        setLocating(false);
        setLocationMessage(locationFailure(e.code, permission));
      },
      { enableHighAccuracy: false, timeout: 15000, maximumAge: 30000 },
    );
  }

  const [transportRequest, setTransportRequest] = useState<NetworkRequest>();
  const [networkRoute, setNetworkRoute] = useState<NetworkMapRoute | null>(
    null,
  );
  const [networkSheet, setNetworkSheet] = useState<SheetPosition>("expanded");
  const networkPanel = useRef<HTMLElement>(null);
  function updateNetworkRoute(route: NetworkMapRoute | null) {
    setNetworkRoute(route);
    if (!route) setNetworkSheet("expanded");
  }
  const mapVisible =
    page === "viagens" ||
    (page === "transportes" && (!mobile || !!networkRoute));
  useEffect(() => {
    if (mapVisible && (dataset || selected)) setMapVisited(true);
  }, [mapVisible, dataset, selected]);
  const sequence = useRef(0),
    plannerPanel = useRef<HTMLElement>(null);
  useEffect(() => {
    const update = () => {
      const [p, query] = location.hash.slice(1).split("?");
      if (location.pathname.startsWith("/admin") && !p) {
        setPage("dados");
        return;
      }
      if (p === "bilhetes" && query) {
        const id = new URLSearchParams(query).get("compra");
        if (validPurchaseReference(id)) setTicketFocus(id);
      }
      // Legacy account links open the dialog without adding a navigation tab.
      if (p === "conta") {
        setAccountOpen(true);
        window.history.replaceState(
          null,
          "",
          location.pathname + location.search + "#viagens",
        );
        setPage("viagens");
        return;
      }
      if (p !== "viagens") cancelQuotes();
      if (p === "favoritos") {
        setPage("viagens");
        setFavoriteDraft((n) => n + 1);
      } else if (p === "avisos" || p === "rede") setPage("transportes");
      else if (pages.some((x) => x[0] === p)) setPage(p as Page);
    };
    update();
    window.addEventListener("hashchange", update);
    window.addEventListener("popstate", update);
    return () => {
      window.removeEventListener("hashchange", update);
      window.removeEventListener("popstate", update);
    };
  }, []);
  useEffect(() => {
    const controller = new AbortController();
    setNetworkError("");
    api("/api/p2/consultar-operadores", { signal: controller.signal })
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (
          failure ||
          typeof r?.versao_dados !== "string" ||
          !r.versao_dados ||
          !Array.isArray(r?.dados?.operadores)
        ) {
          throw new Error(
            failure || t("Não foi possível consultar a rede de transportes."),
          );
        }
        const operadores = responseArray<{ fonte: string }>(r, "operadores");
        setDataset(r.versao_dados);
        setSources([
          ...new Set<string>(
            operadores.map((o) => o.fonte.toUpperCase()),
          ),
        ]);
      })
      .catch((e) => {
        if (!controller.signal.aborted)
          setNetworkError(
            t(
              e instanceof Error && e.message
                ? e.message
                : "Não foi possível carregar a rede de transportes. Tenta novamente.",
            ),
          );
      });
    return () => controller.abort();
  }, [networkAttempt]);
  useEffect(() => {
    setConnections(null);
    if (!selected || page !== "viagens" || selected.numero_transbordos === 0)
      return;
    const controller = new AbortController();
    api("/api/p3/ligacoes", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(selected),
      signal: controller.signal,
    })
      .then((r) => {
        if (!controller.signal.aborted) setConnections(r.ligacoes);
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      });
    return () => controller.abort();
  }, [selected?.id_percurso, page]);
  function navigate(next: Page) {
    if (next !== "viagens") {
      cancelQuotes();
      setPick(null);
    }
    setPage(next);
    const target = next === "dados" ? "/admin" : "/#" + next;
    if (location.pathname + location.hash !== target)
      window.history.pushState(null, "", target);
  }
  function criteria() {
    return {
      ...(transfers !== "" ? { max_transbordos: Number(transfers) } : {}),
      ...(walking !== "" ? { max_distancia_pe: Number(walking) } : {}),
    };
  }
  async function apply(data: SearchResult) {
    return api("/api/p1/filtrar", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pesquisa: data, ...criteria() }),
    }) as Promise<SearchResult>;
  }
  async function search(e: React.FormEvent) {
    e.preventDefault();
    const problem = !origin.value.trim()
      ? t("Indica a origem da viagem.")
      : !destination.value.trim()
        ? t("Indica o destino da viagem.")
        : departure === "later" && (!date || !Number.isFinite(Date.parse(date)))
          ? t("Indica uma data e hora válidas.")
          : departure === "later" && date.slice(0, 10) < lisbonInput().slice(0, 10)
            ? t("Escolhe uma data a partir de hoje.")
          : walking !== "" &&
              (!Number.isInteger(Number(walking)) ||
                Number(walking) < 0 ||
                Number(walking) > 20000)
            ? t("Indica uma distância a pé entre 0 e 20 000 metros.")
            : "";
    if (problem) {
      setError(problem);
      if (mobile) setSheetPosition("expanded");
      window.requestAnimationFrame(() =>
        scrollPlannerTo(".journey-search + .notice"),
      );
      return;
    }
    cancelQuotes();
    const id = ++sequence.current;
    (document.activeElement as HTMLElement)?.blur();
    setBusy(true);
    setEditingSearch(true);
    setError("");
    setPick(null);
    setSelected(null);
    setOriginal(null);
    setResult(null);
    const when = departure === "now" ? localDateTime() : date;
    try {
      const data = (await api(
        "/api/p1/pesquisar",
        {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            origem: origin.value,
            destino: destination.value,
            data_viagem: when.slice(0, 10),
            hora_viagem: when.slice(11),
          }),
        },
        16000,
      )) as SearchResult;
      if (id !== sequence.current) return;
      setOriginal(data);
      const shown =
        transfers !== "" || walking !== "" ? await apply(data) : data;
      if (id !== sequence.current) return;
      setResult(shown);
      setEditingSearch(false);
      setSheetPosition("expanded");
      window.requestAnimationFrame(() => scrollPlannerTo());
      setSelected(null);
      setDataset(data.versao_dados);
    } catch (e) {
      if (id === sequence.current) setError((e as Error).message);
    } finally {
      if (id === sequence.current) setBusy(false);
    }
  }
  async function filter() {
    if (!original) return;
    const id = ++sequence.current;
    cancelQuotes();
    setBusy(true);
    setError("");
    try {
      const data = await apply(original);
      if (id !== sequence.current) return;
      setResult(data);
      setSelected(null);
      setEditingSearch(false);
      setSheetPosition("expanded");
      window.requestAnimationFrame(() => scrollPlannerTo());
    } catch (e) {
      if (id === sequence.current) setError((e as Error).message);
    } finally {
      if (id === sequence.current) setBusy(false);
    }
  }
  async function useFavorite(f: Favorite, target?: "origin" | "destination") {
    const revision = ++sequence.current;
    async function place(value: string, label?: string) {
      if (label) return { value, label };
      const coordinates = value.split(",").map(Number);
      if (coordinates.length === 2 && coordinates.every(Number.isFinite)) {
        const resolved = await namedPlace(
          coordinates[0],
          coordinates[1],
          value,
        );
        return { ...resolved, value };
      }
      return { value, label: value };
    }
    const [favoriteOrigin, favoriteDestination] = await Promise.all([
      f.origem
        ? place(f.origem, f.preferencias?.origem_nome)
        : Promise.resolve(null),
      place(f.destino, f.preferencias?.destino_nome),
    ]);
    if (revision !== sequence.current) return;
    if (target && f.tipo_favorito === "DESTINO") {
      const place = favoriteDestination;
      if (target === "origin") updateOrigin(place);
      else updateDestination(place);
      navigate("viagens");
      return;
    }
    sequence.current++;
    setBusy(false);
    setOriginal(null);
    setResult(null);
    setSelected(null);
    if (favoriteOrigin) updateOrigin(favoriteOrigin);
    setDestination(favoriteDestination);
    setTransfers(
      f.preferencias?.max_transbordos === undefined
        ? ""
        : String(f.preferencias.max_transbordos),
    );
    setWalking(
      f.preferencias?.max_distancia_pe === undefined
        ? ""
        : String(f.preferencias.max_distancia_pe),
    );
    setSheetPosition("expanded");
    navigate("viagens");
  }
  function scrollPlannerTo(selector?: string) {
    const panel = plannerPanel.current;
    const host = mobile
      ? panel?.querySelector<HTMLElement>(".sheet-content")
      : panel;
    if (!host) return;
    const target = selector ? host.querySelector(selector) : null;
    host.scrollTo({
      top: target
        ? host.scrollTop +
          target.getBoundingClientRect().top -
          host.getBoundingClientRect().top
        : 0,
    });
  }
  function changeSheet(next: SheetPosition) {
    setSheetPosition(next);
    if (next === "expanded") {
      window.requestAnimationFrame(() =>
        scrollPlannerTo(
          result && !selected && !editingSearch ? ".search-results" : undefined,
        ),
      );
    } else {
      const active = document.activeElement;
      if (
        active instanceof HTMLElement &&
        plannerPanel.current?.contains(active) &&
        (active instanceof HTMLInputElement ||
          active instanceof HTMLTextAreaElement ||
          active instanceof HTMLSelectElement)
      )
        active.blur();
    }
  }
  function choose(j: Journey) {
    cancelQuotes();
    setSheetPosition("expanded");
    setSelected(j);
    window.requestAnimationFrame(() => {
      scrollPlannerTo();
    });
  }
  return (
    <main
      data-page={page}
      data-network-map={!!networkRoute}
      data-network-sheet={networkSheet}
      data-sheet-position={sheetPosition}
      className={
        "app-shell" +
        (page === "viagens" || page === "transportes"
          ? " is-planning" +
            (page === "viagens" && plannerCollapsed
              ? " planner-is-collapsed"
              : "")
          : "")
      }
    >
      <div className="app-workspace">
        <header className="workspace-header">
          <a
            className="wordmark"
            href="#viagens"
            onClick={(e) => {
              e.preventDefault();
              navigate("viagens");
            }}
          >
            <BrandMark />
            <strong>PentaGo</strong>
          </a>
          <nav
            className={
              "passenger-nav" + (canManageData(account) ? " has-data-tab" : "")
            }
            aria-label={t("Navegação principal")}
          >
            {pages.map(([key, label, icon]) => (
              <a
                key={key}
                href={"#" + key}
                className={page === key ? "current" : ""}
                aria-current={page === key ? "page" : undefined}
                onClick={(e) => {
                  e.preventDefault();
                  navigate(key);
                }}
              >
                <Icon name={icon} />
                {t(label)}
              </a>
            ))}
            {canManageData(account) && (
              <a
                href="/admin"
                className={page === "dados" ? "current" : ""}
                aria-current={page === "dados" ? "page" : undefined}
                onClick={(e) => {
                  e.preventDefault();
                  navigate("dados");
                }}
              >
                <Icon name="database" />
                Dados
              </a>
            )}
          </nav>
          <div className="header-actions">
            <span className="region-tag">Pentágono Urbano</span>
            <label className="language-choice">
              <span className="sr-only">{t("Idioma")}</span>
              <select aria-label={t("Idioma")} value={language} onChange={e=>setLanguage(e.target.value === "en" ? "en" : "pt")}>
                <option value="pt" lang="pt">PT</option><option value="en" lang="en">EN</option>
              </select>
            </label>
            <button
              type="button"
              className="theme-toggle"
              aria-label={dark ? t("Ativar modo claro") : t("Ativar modo escuro")}
              title={dark ? t("Modo claro") : t("Modo escuro")}
              onClick={() => setDark((v) => !v)}
            >
              <Icon name={dark ? "sun" : "moon"} />
            </button>
            <button
              className="avatar-button"
              onClick={() => setAccountOpen(true)}
              aria-label={account ? t("Abrir a minha conta") : t("Iniciar sessão")}
              aria-haspopup="dialog"
              aria-expanded={accountOpen}
            >
              {account ? (
                account.utilizador.slice(0, 1).toUpperCase()
              ) : (
                <Icon name="user" />
              )}
            </button>
          </div>
        </header>
        <div
          hidden={page !== "viagens" && page !== "transportes"}
          className={
            "travel-workspace" +
            (page === "viagens" && plannerCollapsed
              ? " planner-collapsed"
              : "") +
            (page === "transportes" &&
            networkRoute &&
            networkSheet === "collapsed"
              ? " network-collapsed"
              : "")
          }
        >
          <section
            hidden={page !== "viagens"}
            className="planner-pane"
            ref={plannerPanel}
          >
            <MobileSheetControls
              position={sheetPosition}
              onChange={changeSheet}
              panel={plannerPanel}
            />
            <div className="planner-heading">
              <h1 hidden={!mobile && plannerCollapsed}>
                {mobile && sheetPosition === "collapsed" ? (
                  <button
                    type="button"
                    className="sheet-title"
                    onClick={() => changeSheet("expanded")}
                  >
                    <span>
                      {selected
                        ? t("Ver detalhes da viagem")
                        : result
                          ? t("Ver {0} {1}", ranked.length, t(ranked.length === 1 ? "alternativa" : "alternativas"))
                          : t("Para onde vais?")}
                    </span>
                    {mapJourney && (
                      <small>
                        {clock(mapJourney.hora_partida)} →{" "}
                        {clock(mapJourney.hora_chegada)} ·{" "}
                        {duration(mapJourney.duracao_segundos)}
                      </small>
                    )}
                  </button>
                ) : selected ? (
                  t("A tua viagem")
                ) : result && !editingSearch ? (
                  t("Alternativas")
                ) : (
                  t("Planear viagem")
                )}
              </h1>
              <button
                type="button"
                className="planner-toggle"
                aria-expanded={!plannerCollapsed}
                aria-controls="planner-content"
                title={
                  plannerCollapsed
                    ? t("Abrir planeamento")
                    : t("Recolher planeamento")
                }
                onClick={() => setPlannerCollapsed((value) => !value)}
              >
                <svg
                  viewBox="0 0 24 24"
                  width="19"
                  height="19"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.8"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  aria-hidden="true"
                >
                  <rect x="3" y="4" width="18" height="16" rx="2" />
                  <path d="M9 4v16" />
                  <path
                    d={plannerCollapsed ? "m13 9 3 3-3 3" : "m16 9-3 3 3 3"}
                  />
                </svg>
                <span className="sr-only">
                  {plannerCollapsed
                    ? t("Abrir planeamento")
                    : t("Recolher planeamento")}
                </span>
              </button>
            </div>
            <div
              id="planner-content"
              className="sheet-content"
              hidden={mobile ? sheetPosition === "collapsed" : plannerCollapsed}
            >
              <form
                noValidate
                onFocusCapture={(event) => {
                  if (
                    mobile &&
                    event.target instanceof HTMLInputElement &&
                    [
                      "text",
                      "search",
                      "email",
                      "number",
                      "datetime-local",
                    ].includes(event.target.type)
                  ) {
                    setSheetPosition("expanded");
                    if (event.target.closest(".autocomplete"))
                      window.requestAnimationFrame(() => scrollPlannerTo());
                  }
                }}
                hidden={!!selected || (!!result && !editingSearch)}
                className="journey-search"
                onSubmit={(e) => void search(e)}
              >
                {result && editingSearch && (
                  <button
                    type="button"
                    className="text-button"
                    onClick={() => {
                      setEditingSearch(false);
                      window.requestAnimationFrame(() => scrollPlannerTo());
                    }}
                  >
                    <Icon name="back" />{t(" Voltar às alternativas")}</button>
                )}
                <div className="locations">
                  <PlaceAutocomplete
                    label={t("Origem")}
                    onPick={() => {
                      setPick(pick === "origin" ? null : "origin");
                      setSheetPosition("collapsed");
                    }}
                    picking={pick === "origin"}
                    value={origin}
                    onChange={updateOrigin}
                  />
                  <button
                    type="button"
                    className="swap-button"
                    aria-label={t("Trocar origem e destino")}
                    onClick={() => {
                      updateOrigin(destination);
                      updateDestination(origin);
                    }}
                  >
                    <Icon name="swap" />
                  </button>
                  <PlaceAutocomplete
                    label={t("Destino")}
                    onPick={() => {
                      setPick(pick === "destination" ? null : "destination");
                      setSheetPosition("collapsed");
                    }}
                    picking={pick === "destination"}
                    value={destination}
                    onChange={updateDestination}
                  />
                </div>
                <div className="location-actions">
                  <button
                    type="button"
                    className="secondary"
                    disabled={locating}
                    onClick={locate}
                  >
                    <Icon name="locate" />
                    {locating ? t("A localizar…") : t("Usar a minha localização")}
                  </button>
                  {locationMessage && (
                    <small role="status">{t(locationMessage)}</small>
                  )}
                </div>
                <div className="departure-row">
                  <label>{t("Partida")}<select
                      value={departure}
                      onChange={(e) => {
                        setDeparture(e.target.value as "now" | "later");
                        invalidateResults();
                      }}
                    >
                      <option value="now">{t("Sair agora")}</option>
                      <option value="later">{t("Escolher data e hora")}</option>
                    </select>
                  </label>
                  {departure === "later" && (
                    <label>{t("Quando?")}<input
                        type="datetime-local"
                        required
                        min={currentDay + "T00:00"}
                        value={date}
                        onChange={(e) => {
                          setDate(e.target.value);
                          invalidateResults();
                        }}
                      />
                    </label>
                  )}
                </div>
                <button className="primary search-button" disabled={busy}>
                  {busy ? t("A encontrar ligações…") : t("Encontrar viagem")}{" "}
                  <Icon name="arrow" />
                </button>
                {!result &&
                  (origin.label || destination.label || busy || error) && (
                    <button
                      type="button"
                      className="text-button"
                      onClick={clearSearch}
                    >{t("Limpar pesquisa")}</button>
                  )}
                <button
                  type="button"
                  className="filter-toggle"
                  aria-expanded={filters}
                  onClick={() => setFilters((v) => !v)}
                >
                  <Icon name="sliders" />{t(" Preferências")}{" "}
                  <span>{filters ? "−" : "+"}</span>
                </button>
                {filters && (
                  <div className="filter-fields">
                    <label>{t("Máximo de transbordos")}<select
                        value={transfers}
                        onChange={(e) => setTransfers(e.target.value)}
                      >
                        <option value="">{t("Sem filtro")}</option>
                        {[0, 1, 2, 3, 4, 5, 10].map((n) => (
                          <option key={n} value={n}>
                            {n === 0 ? t("Sem transbordos") : n}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>{t("Máximo a pé (metros)")}<input
                        type="number"
                        placeholder={t("Sem filtro")}
                        min="0"
                        max="20000"
                        value={walking}
                        onChange={(e) => setWalking(e.target.value)}
                      />
                    </label>
                    {original && (
                      <button
                        type="button"
                        className="secondary"
                        disabled={busy}
                        onClick={() => void filter()}
                      >{t("Aplicar aos resultados")}</button>
                    )}
                  </div>
                )}
              </form>
              {error && (
                <p className="notice error" role="alert">
                  {t(error)}
                </p>
              )}
              {result && !selected && !editingSearch && (
                <section className="search-results" aria-live="polite">
                  <div className="search-context">
                    <strong>
                      {origin.label} → {destination.label}
                    </strong>
                    <small>
                      {departure === "now"
                        ? t("Pesquisa a partir de agora")
                        : t("Partida a partir das {0} · {1}", date.slice(11, 16), date.slice(0, 10))}
                    </small>
                  </div>
                  <div className="section-heading">
                    <h2>
                      {result.percursos.length}{" "}
                      {result.percursos.length === 1
                        ? t("alternativa")
                        : t("alternativas")}
                    </h2>
                    <button
                      type="button"
                      className="text-button"
                      onClick={() => {
                        setEditingSearch(true);
                        window.requestAnimationFrame(() => scrollPlannerTo());
                      }}
                    >{t("Alterar pesquisa")}</button>
                    {mobile && mapJourney && (
                      <button
                        type="button"
                        className="text-button"
                        onClick={() => changeSheet("collapsed")}
                      >
                        <Icon name="region" />{t(" Ver mapa")}</button>
                    )}
                    <button
                      type="button"
                      className="text-button"
                      onClick={clearSearch}
                    >{t("Limpar pesquisa")}</button>
                  </div>
                  {ranked.length === 0 ? (
                    <div className="empty-state">
                      <h3>{t("Nenhuma ligação encontrada")}</h3>
                      <p>{t("Experimenta outra hora, outro local ou altera os filtros.")}</p>
                    </div>
                  ) : (
                    <>
                      <label className="sort-control">{t("Ordenar por")}<select
                          value={sort}
                          onChange={(e) => {
                            const next = e.target.value as Sort;
                            setSort(next);
                            setShownCount(5);
                          }}
                        >
                          {(Object.keys(sortLabels) as Sort[]).map((key) => (
                            <option key={key} value={key}>
                              {t(sortLabels[key])}
                            </option>
                          ))}
                        </select>
                      </label>
                      {quoting && (
                        <small className="quote-progress" role="status">{t("A consultar preços… ")}{quoteCount}/{transitCount}
                        </small>
                      )}
                      {sort === "price" && (
                        <div className="price-compare">
                          {transitCount === 0 ? (
                            <p>{t("Estas alternativas não incluem transporte público.")}</p>
                          ) : (
                            <small>{t("Comparação entre os preços indicativos disponíveis.")}</small>
                          )}
                        </div>
                      )}
                      <div className="journey-options">
                        {ranked.slice(0, shownCount).map((j) => {
                          const quote = quotes[j.id_percurso];
                          const tags = [
                            leaders.arrival === j.id_percurso &&
                              t("Chegada mais cedo"),
                            leaders.duration === j.id_percurso &&
                              t("Menor duração"),
                            leaders.walking === j.id_percurso && t("Menos a pé"),
                            leaders.transfers === j.id_percurso &&
                              t("Menos transbordos"),
                            !quoting &&
                              quoteCount === transitCount &&
                              leaders.price === j.id_percurso &&
                              t("Menor preço conhecido"),
                          ].filter(
                            (tag): tag is string => typeof tag === "string",
                          );
                          return (
                            <button
                              key={j.id_percurso}
                              className={
                                "journey-option" +
                                (mapJourney?.id_percurso === j.id_percurso
                                  ? " selected"
                                  : "")
                              }
                              onClick={() => choose(j)}
                            >
                              {(tags.length > 0 ||
                                mapJourney?.id_percurso === j.id_percurso) && (
                                <div className="option-tags">
                                  {mapJourney?.id_percurso ===
                                    j.id_percurso && (
                                    <span>{t("Visível no mapa")}</span>
                                  )}
                                  {tags.map((tag) => (
                                    <span key={String(tag)}>{tag}</span>
                                  ))}
                                </div>
                              )}
                              <div className="option-heading">
                                <strong>
                                  {clock(j.hora_partida)} <span>→</span>{" "}
                                  {clock(j.hora_chegada)}
                                </strong>
                                <b>{duration(j.duracao_segundos)}</b>
                              </div>
                              <div className="route-chain">
                                {j.etapas.map((stage, i) => (
                                  <span className="route-step" key={stage.seq}>
                                    {i > 0 && (
                                      <span
                                        className="route-separator"
                                        aria-hidden="true"
                                      >
                                        ›
                                      </span>
                                    )}
                                    {stage.modo === "WALK" ? (
                                      <span
                                        className="walking-chip"
                                        title={t("A pé")}
                                      >
                                        <Icon name="walk" />
                                        <span className="sr-only">{t("A pé")}</span>
                                      </span>
                                    ) : (
                                      <span
                                        style={badgeColors(
                                          stage.fonte,
                                          railMode(stage.modo)
                                            ? "RAIL"
                                            : stage.modo,
                                          stage.cor_linha,
                                        )}
                                        className={`route-badge transit-chip ${railMode(stage.modo) ? "rail-chip" : "bus-chip"}`}
                                      >
                                        <Icon
                                          name={
                                            railMode(stage.modo)
                                              ? "train"
                                              : stage.modo === "BUS"
                                                ? "bus"
                                                : "route"
                                          }
                                        />
                                        {stage.linha || modeName(stage.modo)}
                                      </span>
                                    )}
                                  </span>
                                ))}
                              </div>
                              <p className="option-operators">
                                {[
                                  ...new Set(
                                    j.etapas
                                      .filter((s) => s.modo !== "WALK")
                                      .map((s) => s.nome_operador)
                                      .filter(Boolean),
                                  ),
                                ].join(" · ") || ""}
                              </p>
                              <div className="option-meta">
                                <span>
                                  {hasTransit(j)
                                    ? j.numero_transbordos === 0
                                      ? t("Direto")
                                      : `${j.numero_transbordos} transbordo${j.numero_transbordos === 1 ? "" : "s"}`
                                    : t("A pé")}
                                </span>
                                <span>
                                  <Icon name="walk" />
                                  {j.distancia_pe === null
                                    ? t("Distância indisponível")
                                    : walkingDistance(j.distancia_pe)}
                                </span>
                              </div>
                              {quote?.state === "known" && (
                                <div className="option-price">
                                  {new Intl.NumberFormat(passengerLocale(), {
                                    style: "currency",
                                    currency: quote.currency,
                                  }).format(quote.amount)}{" "}
                                  <small>{t("indicativo")}</small>
                                </div>
                              )}
                              {quote && quote.state !== "known" && (
                                <small className="option-price-unavailable">
                                  {quote.state === "error"
                                    ? t("Preço por confirmar")
                                    : t("Preço indisponível")}
                                </small>
                              )}
                              <small className="option-link">{t("Ver viagem ")}<Icon name="arrow" />
                              </small>
                            </button>
                          );
                        })}
                      </div>
                      {ranked.length > shownCount && (
                        <button
                          className="secondary show-more"
                          onClick={() => setShownCount((n) => n + 5)}
                        >{t("Mostrar mais ")}{Math.min(5, ranked.length - shownCount)}{" "}{t("alternativas")}</button>
                      )}
                    </>
                  )}
                </section>
              )}
              {page === "viagens" && selected && (
                <div className="journey-detail" key={selected.id_percurso}>
                  <div className="detail-toolbar">
                    <button
                      type="button"
                      className="text-button"
                      aria-label={t("Voltar às alternativas")}
                      onClick={() => {
                        setSelected(null);
                        setEditingSearch(false);
                        setSheetPosition("expanded");
                        window.requestAnimationFrame(() =>
                          scrollPlannerTo(".search-results"),
                        );
                      }}
                    >
                      <Icon name="back" />{t(" Alternativas")}</button>
                    {mobile && (
                      <button
                        type="button"
                        className="text-button"
                        onClick={() => changeSheet("collapsed")}
                      >
                        <Icon name="region" />{t(" Ver mapa")}</button>
                    )}
                    <button
                      type="button"
                      className="text-button"
                      onClick={clearSearch}
                    >{t("Limpar pesquisa")}</button>
                    <strong>
                      {clock(selected.hora_partida)} →{" "}
                      {clock(selected.hora_chegada)}
                    </strong>
                  </div>
                  <div className="detail-summary">
                    <strong>
                      {origin.label} → {destination.label}
                    </strong>
                    <RouteFavoriteButton
                      account={account}
                      origin={origin.value}
                      destination={destination.value}
                      originLabel={origin.label}
                      destinationLabel={destination.label}
                      onLogin={() => setAccountOpen(true)}
                    />
                  </div>
                  <JourneyNotices journey={selected} />
                  <JourneyDetails
                    journey={selected}
                    connections={connections}
                    onLine={(line) => {
                      setTransportRequest({
                        line,
                        date: new Date(
                          selected.hora_partida,
                        ).toLocaleDateString("en-CA", {
                          timeZone: "Europe/Lisbon",
                        }),
                        revision: Date.now(),
                      });
                      navigate("transportes");
                    }}
                  />
                  {selected.etapas.some((s) => s.modo !== "WALK") && (
                    <PurchasePanel
                      key={
                        selected.id_percurso +
                        ":" +
                        (account?.id_conta ?? "anon")
                      }
                      journey={selected}
                      account={account}
                      onLogin={() => setAccountOpen(true)}
                    />
                  )}
                </div>
              )}
              {!result && (
                <div className="context-favorites">
                  {" "}
                  <FavoritesPanel
                    key={account?.id_conta ?? "anon"}
                    account={account}
                    origin={origin.value}
                    destination={destination.value}
                    originLabel={origin.label}
                    destinationLabel={destination.label}
                    draftRevision={favoriteDraft}
                    transfers={transfers === "" ? undefined : Number(transfers)}
                    walking={walking === "" ? undefined : Number(walking)}
                    onUse={useFavorite}
                    onLogin={() => setAccountOpen(true)}
                  />
                  {favoriteDraft > 0 && (
                    <button
                      className="text-button"
                      onClick={() => setFavoriteDraft(0)}
                    >{t("Fechar guardados")}</button>
                  )}
                </div>
              )}
            </div>
          </section>
          <section
            hidden={page !== "transportes"}
            className="planner-pane network-pane"
            ref={networkPanel}
          >
            {networkRoute && (
              <>
                <MobileSheetControls
                  position={networkSheet}
                  onChange={setNetworkSheet}
                  panel={networkPanel}
                  contentId="network-content"
                  label={t("rede")}
                />
                {networkSheet === "collapsed" && (
                  <div className="network-sheet-heading">
                    {!mobile && (
                      <button
                        type="button"
                        className="planner-toggle"
                        aria-controls="network-content"
                        aria-expanded={false}
                        title={t("Abrir rede")}
                        aria-label={t("Abrir rede")}
                        onClick={() => setNetworkSheet("expanded")}
                      >
                        <Icon name="panel-open" />
                      </button>
                    )}
                    {mobile && (
                      <button
                        type="button"
                        className="sheet-title"
                        onClick={() => setNetworkSheet("expanded")}
                      >
                        {networkRoute.stops.find(
                          (s) => s.id_paragem === networkRoute.selectedStopId,
                        )?.nome || t("Consultar rede")}
                      </button>
                    )}
                  </div>
                )}
              </>
            )}
            <div
              id="network-content"
              className="network-content"
              hidden={!!networkRoute && networkSheet === "collapsed"}
            >
              <TransportPanel
                request={transportRequest}
                account={account}
                onLogin={() => setAccountOpen(true)}
                visible={page === "transportes"}
                onMapRoute={updateNetworkRoute}
                onCollapse={
                  !mobile && networkRoute
                    ? () => setNetworkSheet("collapsed")
                    : undefined
                }
                onUseStop={(stop, target) => {
                  const location = {
                    value:
                      stop.id_motor ??
                      String(stop.latitude) + "," + String(stop.longitude),
                    label: stop.nome,
                  };
                  if (target === "origin") updateOrigin(location);
                  else updateDestination(location);
                  setSheetPosition("expanded");
                  navigate("viagens");
                }}
              />
            </div>
          </section>
          <div className={"map-pane" + (selected ? " has-details" : "")}>
            {pick && (
              <div className="map-pick-banner" role="status">{t("Toca no mapa para escolher")}{" "}
                {pick === "origin" ? t("a origem") : t("o destino")}
                <button
                  className="secondary"
                  onClick={() => {
                    setPick(null);
                    setSheetPosition("expanded");
                  }}
                >{t("Cancelar")}</button>
              </div>
            )}
            {page === "viagens" && !dataset && !selected && (
              <div className="map-loading" role="status">
                <p>{networkError || t("A carregar o mapa…")}</p>
                {networkError && (
                  <button
                    type="button"
                    className="secondary"
                    onClick={() => setNetworkAttempt((value) => value + 1)}
                  >{t("Tentar novamente")}</button>
                )}
              </div>
            )}
            {(mapVisible || mapVisited) && (dataset || selected) && (
              <Suspense
                fallback={
                  <div className="map-loading" role="status">{t("A carregar mapa…")}</div>
                }
              >
                <JourneyMap
                  key={(dark ? "dark" : "light") + language}
                  dark={dark}
                  journey={page === "viagens" ? mapJourney : null}
                  sources={sources}
                  visible={mapVisible}
                  network={page === "transportes" ? networkRoute : null}
                  onStop={(id) => {
                    setNetworkSheet("expanded");
                    setTransportRequest({ stop: id, revision: Date.now() });
                    navigate("transportes");
                  }}
                  dataset={dataset}
                  position={position}
                  sheetPosition={page === "viagens" ? sheetPosition : undefined}
                  onPick={
                    pick
                      ? (lat, lon) => {
                          const target = pick;
                          const id = ++locationSequence.current;
                          setLocating(false);
                          const fallback = t("Local no mapa ({0}, {1})", lat.toFixed(4), lon.toFixed(4));
                          const place = {
                            value: `${lat.toFixed(6)},${lon.toFixed(6)}`,
                            label: fallback,
                          };
                          if (target === "origin") setOrigin(place);
                          else setDestination(place);
                          invalidateResults();
                          setPick(null);
                          setPlannerCollapsed(false);
                          setSheetPosition("expanded");
                          void namedPlace(lat, lon, fallback).then((named) => {
                            if (id !== locationSequence.current) return;
                            const update = (current: LocationValue) =>
                              current.value === place.value ? named : current;
                            if (target === "origin") setOrigin(update);
                            else setDestination(update);
                          });
                        }
                      : undefined
                  }
                />
              </Suspense>
            )}
          </div>
        </div>
        <div hidden={page !== "bilhetes"}>
          <TicketsPanel
            key={account?.id_conta ?? "anon"}
            account={account}
            visible={page === "bilhetes"}
            focus={ticketFocus}
            onClearFocus={() => {
              setTicketFocus(undefined);
              location.hash = "bilhetes";
            }}
            onLogin={() => setAccountOpen(true)}
          />
        </div>
        <div hidden={page !== "dados"}>
          <AdminPanel
            account={account}
            visible={page === "dados"}
            onLogin={() => setAccountOpen(true)}
            onUnauthorized={() => {
              void api("/api/p6/sessao")
                .then((state) =>
                  setAccount(state.autenticado ? state.conta : null),
                )
                .catch(() => setAccount(null));
            }}
          />
        </div>
        <footer className="app-footer">{t("PentaGo · Protótipo académico da Universidade do Minho · Pagamentos e bilhetes simulados")}{" "}
        </footer>
      </div>
      <AccountDialog
        open={accountOpen}
        onClose={() => setAccountOpen(false)}
        onSession={setAccount}
      />
    </main>
  );
}
