import { t, passengerLocale } from "./i18n";
import { railService, variantLabel } from "./networkLabels";
import { badgeColors, routeColor } from "./operatorColors";
import {
  formatClock,
  formatServiceTime,
  departureCutoff,
  lisbonInput,
  lisbonInstant,
  departureCountdown,
  tripPassageTime,
} from "./timeFormat";
import { locationBlockReason, locationFailure } from "./geolocation";
import { useEffect, useRef, useState } from "react";
import { Icon } from "./Brand";
import { PlaceAutocomplete, type LocationValue } from "./PlaceAutocomplete";
import { api, sessionMutation } from "./http";
import { ServicePanel } from "./ServicePanel";
import { operatorWebsite } from "./operatorWebsite";
import { networkFailure, responseArray, responseObject } from "./networkResponse";
import { useCurrentDay } from "./useCurrentDay";
import type { Account } from "./AccountPanel";
export type NetworkRequest = {
  line?: string;
  stop?: string;
  date?: string;
  revision: number;
};
export type NetworkMapRoute = {
  geometry: number[][];
  stops: {
    id_paragem: string;
    nome: string;
    latitude: number;
    longitude: number;
  }[];
  mode?: string;
  lineId?: string;
  source?: string;
  color?: string;
  selectedStopId?: string;
};
type Result = {
  tipo: "LINHA" | "PARAGEM" | "OPERADOR";
  id: string;
  codigo: string;
  nome: string;
  descricao: string;
  fonte: string;
  modo: string;
  cor_linha?: string;
  tem_servico_na_data?: boolean | number;
};
type Favorite = {
  id_favorito: string;
  tipo_favorito: string;
  destino: string;
  designacao: string;
};
type Variant = {
  id_viagem: string;
  chave_variante?: string;
  sentido?: string;
  destino: string;
  partida_segundos: number;
  paragens: number;
  partidas?: number;
  origem?: string;
  termino?: string;
  percurso_numero?: number;
};
type Stop = {
  id_paragem: string;
  nome: string;
  latitude: number;
  longitude: number;
  id_motor?: string;
  fonte?: string;
  ordem?: number;
  partida_segundos?: number;
  chegada_segundos?: number;
};
type Line = {
  id_linha: string;
  designacao: string;
  nome: string;
  operador?: string;
  modo?: string;
  id_operador?: string;
  cor_linha?: string;
  fonte?: string;
};
type Pattern = Line & {
  paragens: Stop[];
  geometria: number[][];
  sentido?: string;
  destino?: string;
};
type Departure = {
  id_linha?: string;
  linha: string;
  destino: string;
  operador: string;
  partida: string;
  partida_programada: string;
  tempo_real: boolean;
  cancelada: boolean;
};
type Schedule = {
  id_viagem: string;
  data_servico: string;
  partida_segundos: number;
  partida_programada?: string;
  hora: string;
  destino: string;
  nome_paragem: string;
  previsao?: string;
  estado_rt?: string;
};
const today = () =>
  new Date().toLocaleDateString("en-CA", { timeZone: "Europe/Lisbon" });
const clock = (s: string) => (s ? formatClock(s) : "—");

/** P2 browser: every network search is paged by the backend, favourites belong to P4. */
export function TransportPanel({
  request,
  account,
  onLogin,
  onUseStop,
  onMapRoute,
  onCollapse,
  visible = true,
}: {
  request?: NetworkRequest;
  account: Account | null;
  onLogin: () => void;
  onUseStop: (stop: Stop, target: "origin" | "destination") => void;
  onMapRoute: (route: NetworkMapRoute | null) => void;
  onCollapse?: () => void;
  visible?: boolean;
}) {
  const [view, setView] = useState<"all" | "nearby" | "saved">("all"),
    [query, setQuery] = useState(""),
    [search, setSearch] = useState("");
  const [mode, setMode] = useState("ALL"),
    [operator, setOperator] = useState(""),
    [municipality, setMunicipality] = useState(""),
    [filters, setFilters] = useState(false);
  const [operators, setOperators] = useState<
      { id_operador: string; nome: string }[]
    >([]),
    [results, setResults] = useState<Result[]>([]),
    [offset, setOffset] = useState(0),
    [more, setMore] = useState(false),
    [version, setVersion] = useState("");
  const [municipalities, setMunicipalities] = useState<[string,string][]>([]);
  useEffect(() => {
    const controller = new AbortController();
    api("/api/p2/municipios", {signal: controller.signal})
      .then(data => setMunicipalities(data.municipios.map((m: {codigo: string; nome: string}): [string,string] => [m.codigo,m.nome])))
      .catch(() => { /* Network consultation remains usable without the territorial selector. */ });
    return () => controller.abort();
  }, []);
  const currentDay = useCurrentDay();
  const [operatorInfo,setOperatorInfo] = useState<{nome?: string; website?: string; municipios: {codigo: string}[]; linhas: {id_linha: string; designacao?: string; nome?: string}[]} | null>(null);
  const [serviceOpen,setServiceOpen] = useState(false);
  const [operatorOpen,setOperatorOpen] = useState(false);
  const [operatorError,setOperatorError] = useState("");
  const [line, setLine] = useState(""),
    [lineInfo, setLineInfo] = useState<Line | null>(null),
    [lineLoading, setLineLoading] = useState(false),
    [variantsLoading, setVariantsLoading] = useState(false),
    [stopId, setStopId] = useState(""),
    [stop, setStop] = useState<(Stop & { linhas: Line[] }) | null>(null);
  const [variants, setVariants] = useState<Variant[]>([]),
    [variantOffset, setVariantOffset] = useState(0),
    [moreVariants, setMoreVariants] = useState(false),
    [trip, setTrip] = useState(""),
    [pattern, setPattern] = useState<Pattern | null>(null);
  const [selectedDeparture, setSelectedDeparture] = useState<Schedule | null>(null);
  const selectedPatternKey = useRef<string | undefined>(undefined);
  useEffect(() => {
    const selected = variants.find((v) => v.id_viagem === trip);
    if (selected) selectedPatternKey.current = selected.chave_variante;
  }, [variants, trip]);
  const [scheduleRefresh, setScheduleRefresh] = useState(0);
  const [tab, setTab] = useState<"departures" | "route">("departures"),
    [date, setDate] = useState(today()),
    [fromTime, setFromTime] = useState(() => formatClock(new Date())),
    [followNow, setFollowNow] = useState(true),
    [scheduleStop, setScheduleStop] = useState(""),
    [scheduleOffset, setScheduleOffset] = useState(0),
    [schedule, setSchedule] = useState<Schedule[]>([]);
  useEffect(() => { setSelectedDeparture(null); }, [line, date]);
  const [countdownNow, setCountdownNow] = useState(Date.now);
  const [departures, setDepartures] = useState<Departure[]>([]),
    [at, setAt] = useState(new Date().toISOString()),
    [stopWhen, setStopWhen] = useState(() => lisbonInput()),
    [stopFollowNow, setStopFollowNow] = useState(true),
    [cursor, setCursor] = useState(""),
    [nextCursor, setNextCursor] = useState("");
  const validStopWhen = !!lisbonInstant(stopWhen) && stopWhen.slice(0, 10) >= currentDay;
  const [center, setCenter] = useState<{ lat: number; lon: number }>(),
    [place, setPlace] = useState<LocationValue>({ value: "", label: "" }),
    [nearby, setNearby] = useState<(Stop & { distancia_m: number })[]>([]),
    [nearbyOffset, setNearbyOffset] = useState(0),
    [nearbyMore, setNearbyMore] = useState(false);
  const [favorites, setFavorites] = useState<Favorite[]>([]),
    [error, setError] = useState(""),
    [pendingRequests, setPendingRequests] = useState(0),
    [refresh, setRefresh] = useState(0),
    [locating, setLocating] = useState(false);
  const busy = pendingRequests > 0;
  function beginRequest() {
    let finished = false;
    setPendingRequests((n) => n + 1);
    return () => {
      if (finished) return;
      finished = true;
      setPendingRequests((n) => n - 1);
    };
  }
  const mapCallback = useRef(onMapRoute);
  mapCallback.current = onMapRoute;
  const locationRevision = useRef(0);
  const catalogCache = useRef({ key: "", receivedAt: 0 });
  const favoriteAccount = useRef(account?.id_conta);
  favoriteAccount.current = account?.id_conta;
  const versionQuery = () =>
    version ? "&versao_dados=" + encodeURIComponent(version) : "";
  useEffect(() => {
    const timer = window.setTimeout(() => {
      setSearch(query.trim());
      setOffset(0);
    }, 300);
    return () => window.clearTimeout(timer);
  }, [query]);
  useEffect(() => {
    const controller = new AbortController();
    api("/api/p2/consultar-operadores", { signal: controller.signal })
      .then((r) => {
        setOperators(responseArray(r, "operadores"));
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      });
    return () => controller.abort();
  }, [refresh]);
  useEffect(() => {
    setOperatorInfo(null);setOperatorError("");
    if(!operator || !operatorOpen || !visible)return;
    const controller=new AbortController();
    const params=new URLSearchParams({id_operador:operator,limite:"100"});
    if(version)params.set("versao_dados",version);
    api("/api/p2/consultar-operador?"+params,{signal:controller.signal})
      .then(r=>{if(controller.signal.aborted)return;const failure=networkFailure(r);if(failure){setOperatorInfo(null);setOperatorError(failure);}else setOperatorInfo(responseObject(r));})
      .catch(e=>{if(!controller.signal.aborted)setOperatorError(e.message);});
    return ()=>controller.abort();
  },[operator,operatorOpen,version,visible]);
  useEffect(()=>setServiceOpen(false),[line]);
  useEffect(() => {
    if (view !== "all" || line || stopId) return;
    const controller = new AbortController();
    const params = new URLSearchParams({
      q: search,
      modo: mode,
      id_operador: operator,
      municipio: municipality,
      limite: "40",
      data: date,
      inicio: String(offset),
    });
    const key = params.toString() + ":" + refresh;
    if (catalogCache.current.key === key && Date.now() - catalogCache.current.receivedAt < 30000) return;
    const finish = beginRequest();
    setError("");
    api("/api/p2/pesquisar-rede?" + params, { signal: controller.signal })
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setResults([]);
          setMore(false);
          setVersion("");
          setError(failure);
          return;
        }
        setResults(responseArray(r, "resultados"));
        setMore(Boolean(r.dados?.mais));
        setVersion(typeof r.versao_dados === "string" ? r.versao_dados : "");
        catalogCache.current = { key, receivedAt: Date.now() };
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
      });
    return () => controller.abort();
  }, [
    view,
    search,
    mode,
    operator,
    municipality,
    offset,
    line,
    stopId,
    visible,
    refresh,
    date,
  ]);
  useEffect(() => {
    setFavorites([]);
    if (!account) return;
    const controller = new AbortController();
    api("/api/p4/favoritos", { signal: controller.signal })
      .then((r) => {
        if (!controller.signal.aborted)
          setFavorites(
            responseArray<Favorite>(r, "favoritos").filter((f) =>
              ["LINHA", "PARAGEM"].includes(f.tipo_favorito),
            ),
          );
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      });
    return () => controller.abort();
  }, [account?.id_conta, refresh]);
  async function favorite(kind: "LINHA" | "PARAGEM", id: string, name: string) {
    if (!account) {
      onLogin();
      return;
    }
    const owner = account.id_conta;
    const finish = beginRequest();
    setError("");
    try {
      const existing = favorites.find(
        (f) => f.tipo_favorito === kind && f.destino === id,
      );
      if (existing)
        await sessionMutation(
          "/api/p4/favoritos/" + existing.id_favorito,
          undefined,
          "DELETE",
        );
      else
        await sessionMutation("/api/p4/favoritos", {
          tipo_favorito: kind,
          designacao: name.slice(0, 100),
          destino: id,
          preferencias: {},
        });
      if (owner === favoriteAccount.current) setRefresh((n) => n + 1);
    } catch (e) {
      if (owner === favoriteAccount.current) setError((e as Error).message);
    } finally {
      finish();
    }
  }
  const saved = (kind: string, id: string) =>
    favorites.some((f) => f.tipo_favorito === kind && f.destino === id);
  function selectLine(id: string) {
    const result = results.find((r) => r.tipo === "LINHA" && r.id === id);
    setLineInfo(stop?.linhas.find((l) => l.id_linha === id) ?? (result ? {
      id_linha: id, designacao: result.codigo, nome: result.nome,
      operador: result.descricao, fonte: result.fonte, modo: result.modo, cor_linha: result.cor_linha,
    } : null));
    selectedPatternKey.current = undefined;
    mapCallback.current({ geometry: [], stops: [], lineId: id });
    setLine(id);
    setStopId("");
    setStop(null);
    setTrip("");
    setPattern(null);
    setVariants([]);
    setSchedule([]);
    setVariantOffset(0);
    setTab("departures");
    setScheduleOffset(0);
    setFromTime(date === today() ? formatClock(new Date()) : "00:00");

    setFollowNow(date === today());
    setError("");
  }
  function selectStop(id: string) {
    mapCallback.current(null);
    setStopId(id);
    setLine("");
    setPattern(null);
    setStop(null);
    setDepartures([]);
    setCursor("");
    setAt(new Date().toISOString());
    setStopWhen(lisbonInput());
    setStopFollowNow(true);
    setError("");
  }
  function reset() {
    setLine("");
    setStopId("");
    setStop(null);
    setPattern(null);
    setTrip("");
    mapCallback.current(null);
    setError("");
  }
  useEffect(() => {
    if (!request) return;
    if (request.stop) selectStop(request.stop);
    else if (request.line) selectLine(request.line);
    if (request.date) {
      const requestedDay = request.date < today() ? today() : request.date;
      setDate(requestedDay);
      setFollowNow(requestedDay === today());
      setFromTime(requestedDay === today() ? formatClock(new Date()) : "00:00");
      setScheduleOffset(0);
    }
  }, [request?.revision]);
  useEffect(() => {
    if (!visible || !stopId) return;
    const controller = new AbortController();
    const finish = beginRequest();
    api(
      "/api/p2/consultar-paragem?id_paragem=" +
        encodeURIComponent(stopId) +
        versionQuery(),
      { signal: controller.signal },
    )
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        const data = failure
          ? null
          : responseObject<Stop & { linhas: Line[] }>(r);
        if (!data || !Array.isArray(data.linhas)) {
          setStop(null);
          mapCallback.current(null);
          setError(failure || "Não foi possível consultar a rede de transportes.");
          return;
        }
        setVersion(typeof r.versao_dados === "string" ? r.versao_dados : "");
        setStop(data);
        mapCallback.current({
          geometry: [],
          stops: [data],
          selectedStopId: data.id_paragem,
        });
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
      });
    return () => controller.abort();
  }, [stopId, visible, refresh]);
  useEffect(() => {
    if (!visible || !stop || stop.linhas.length === 0) return;
    const controller = new AbortController();
    const finish = beginRequest();
    const params = new URLSearchParams({
      id_paragem: stop.id_paragem,
      instante: at,
      cursor,
      versao_dados: version,
    });
    api("/api/p2/proximas-partidas?" + params, { signal: controller.signal })
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setDepartures([]);
          setNextCursor("");
          setError(failure);
          return;
        }
        setDepartures(responseArray(r, "partidas"));
        setNextCursor(typeof r.dados?.cursor === "string" ? r.dados.cursor : "");
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
      });
    return () => controller.abort();
  }, [stop, at, cursor, visible]);
  useEffect(() => {
    if (!visible || !stop || !stopFollowNow || cursor) return;
    const update = () => setCountdownNow(Date.now());
    update();
    const timer = window.setInterval(update, 1000 * 15);
    return () => window.clearInterval(timer);
  }, [visible, stop, stopFollowNow, cursor]);
  useEffect(() => {
    if (!visible || !stop || cursor || !stopFollowNow) return;
    const timer = window.setInterval(() => {
      if (document.visibilityState === "visible") {
        setAt(new Date().toISOString());
        setStopWhen(lisbonInput());
      }
    }, 30000);
    return () => window.clearInterval(timer);
  }, [stop, cursor, visible, stopFollowNow]);
  useEffect(() => {
    if (!visible || !line || lineInfo) return;
    const controller = new AbortController();
    setLineLoading(true);
    api("/api/p2/consultar-linha?" + new URLSearchParams({ id_linha: line, limite: "1" }) + versionQuery(), { signal: controller.signal })
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setError(failure);
          return;
        }
        const data = responseObject<Line>(r);
        if (data && r.dados?.id_linha) setLineInfo(data);
      })
      .catch((e) => { if (!controller.signal.aborted) setError(e.message); })
      .finally(() => { if (!controller.signal.aborted) setLineLoading(false); });
    return () => { controller.abort(); setLineLoading(false); };
  }, [line, visible, refresh]);
  useEffect(() => {
    if (!visible || !line) return;
    const controller = new AbortController();
    const finish = beginRequest();
    setVariantsLoading(true);
    setError("");
    api(
      "/api/p2/consultar-variantes?" +
        new URLSearchParams({
          id_linha: line,
          data: date,
          hora: fromTime,
          agora: String(followNow),
          vista: tab === "route" ? "percursos" : "partidas",
          inicio: String(variantOffset),
          limite: "50",
        }) +
        versionQuery(),
      { signal: controller.signal },
    )
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setVariants([]);
          setMoreVariants(false);
          setPattern(null);
          mapCallback.current({ geometry: [], stops: [], lineId: line });
          setError(failure);
          return;
        }
        const list = responseArray<Variant>(r, "variantes");
        setVersion(typeof r.versao_dados === "string" ? r.versao_dados : "");
        setVariants(list);
        setMoreVariants(Boolean(r.dados?.mais));
        if (list.length === 0) {
          setPattern(null);
          setSelectedDeparture(null);
          setSchedule([]);
          setScheduleStop("");
          mapCallback.current({ geometry: [], stops: [], lineId: line });
        }
        setTrip((old) =>
          list.some((v) => v.id_viagem === old)
            ? old
            : (list.find(
                (v) =>
                  v.chave_variante &&
                  v.chave_variante === selectedPatternKey.current,
              )?.id_viagem ??
              list[0]?.id_viagem ??
              ""),
        );
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
        if (!controller.signal.aborted) setVariantsLoading(false);
      });
    return () => { controller.abort(); setVariantsLoading(false); };
  }, [
    line,
    date,
    fromTime,
    tab,
    variantOffset,
    visible,
    refresh,
    scheduleRefresh,
  ]);
  useEffect(() => {
    if (!visible || !line || !trip) return;
    const controller = new AbortController();
    setPattern(null);
    mapCallback.current({ geometry: [], stops: [], lineId: line });
    const finish = beginRequest();
    api(
      "/api/p2/consultar-percurso?" +
        new URLSearchParams({ id_linha: line, id_viagem: selectedDeparture?.id_viagem ?? trip }) +
        versionQuery(),
      { signal: controller.signal },
    )
      .then((r) => {
        if (controller.signal.aborted) return;
        const p = r.dados as Pattern;
        setPattern(p);
        setScheduleStop((old) =>
          p.paragens.some((s) => s.id_paragem === old)
            ? old
            : (p.paragens[0]?.id_paragem ?? ""),
        );
        setScheduleOffset(0);
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
      });
    return () => controller.abort();
  }, [line, trip, selectedDeparture, visible]);
  useEffect(() => {
    if (!visible || !line || !pattern) return;
    mapCallback.current({
      geometry: pattern.geometria,
      stops: pattern.paragens,
      mode: pattern.modo,
      lineId: line,
      source: pattern.fonte,
      color: routeColor(pattern.fonte, pattern.modo, pattern.cor_linha),
      selectedStopId: scheduleStop,
    });
  }, [line, pattern, scheduleStop, visible]);
  useEffect(() => {
    if (!visible || !line || tab !== "departures") return;
    const update = () => {
      if (document.visibilityState !== "visible") return;
      if (followNow && scheduleOffset === 0) {
        setDate(today());
        setFromTime(formatClock(new Date()));
      }
      setScheduleRefresh((n) => n + 1);
    };
    const timer = window.setInterval(update, 30000);
    return () => window.clearInterval(timer);
  }, [visible, line, followNow, scheduleOffset, tab]);
  useEffect(() => {
    setSchedule([]);
  }, [line, trip, scheduleStop, date]);
  useEffect(() => {
    if (!visible || !line || !scheduleStop || tab !== "departures" || !pattern)
      return;
    const controller = new AbortController();
    const finish = beginRequest();
    const params = new URLSearchParams({
      id_linha: line,
      id_paragem: scheduleStop,
      id_variante: trip,
      data: date,
      inicio: String(scheduleOffset),
      limite: "20",
      desde_segundos: String(departureCutoff(fromTime)),
      agora: String(followNow),
      ...(pattern.sentido ? { sentido: pattern.sentido } : {}),
    });
    async function refreshSchedule() {
      try {
        if (document.visibilityState !== "visible") return;
        const r = await api(
          "/api/p2/consultar-horarios-data?" + params + versionQuery(),
          {
            signal: controller.signal,
          },
        );
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setSchedule([]);
          setError(failure);
          return;
        }
        setSchedule(responseArray(r, "horarios"));
      } catch (e) {
        if (!controller.signal.aborted) setError((e as Error).message);
      } finally {
        finish();
      }
    }
    void refreshSchedule();
    return () => controller.abort();
  }, [
    line,
    trip,
    scheduleStop,
    date,
    fromTime,
    scheduleOffset,
    tab,
    pattern,
    visible,
    scheduleRefresh,
  ]);
  useEffect(() => {
    if (!visible || view !== "nearby" || !center) return;
    const controller = new AbortController();
    const finish = beginRequest();
    api(
      "/api/p2/paragens-proximas?" +
        new URLSearchParams({
          lat: String(center.lat),
          lon: String(center.lon),
          raio: "1000",
          limite: "30",
          inicio: String(nearbyOffset),
        }) +
        versionQuery(),
      { signal: controller.signal },
    )
      .then((r) => {
        if (controller.signal.aborted) return;
        const failure = networkFailure(r);
        if (failure) {
          setNearby([]);
          setNearbyMore(false);
          mapCallback.current({ geometry: [], stops: [] });
          setError(failure);
          return;
        }
        const list = responseArray<Stop & { distancia_m: number }>(
          r,
          "paragens",
        );
        setVersion(typeof r.versao_dados === "string" ? r.versao_dados : "");
        setNearby(list);
        setNearbyMore(Boolean(r.dados?.mais));
        mapCallback.current({ geometry: [], stops: list });
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      })
      .finally(() => {
        finish();
      });
    return () => controller.abort();
  }, [view, center, nearbyOffset, visible, refresh]);
  async function manualCenter(value: LocationValue) {
    const revision = ++locationRevision.current;
    setLocating(false);
    setPlace(value);
    const parts = value.value.split(",").map(Number);
    if (
      parts.length === 2 &&
      value.value.split(",").every((s) => s.trim() !== "") &&
      parts.every(Number.isFinite)
    ) {
      setCenter({ lat: parts[0], lon: parts[1] });
      setNearbyOffset(0);
    } else if (value.value && value.value !== value.label) {
      try {
        const r = await api(
          "/api/p2/consultar-paragem?id_paragem=" +
            encodeURIComponent(value.value),
        );
        if (revision !== locationRevision.current) return;
        const failure = networkFailure(r);
        const data = failure
          ? null
          : responseObject<{ latitude: number; longitude: number }>(r);
        if (
          !data ||
          !Number.isFinite(data.latitude) ||
          !Number.isFinite(data.longitude)
        ) {
          setError(failure || "Não foi possível consultar a rede de transportes.");
          return;
        }
        setCenter({ lat: data.latitude, lon: data.longitude });
        setNearbyOffset(0);
      } catch (e) {
        if (revision === locationRevision.current)
          setError((e as Error).message);
      }
    }
  }
  function locate() {
    const blocked = locationBlockReason();
    if (blocked) {
      setError(blocked);
      return;
    }
    const revision = ++locationRevision.current;
    setLocating(true);
    setError("");
    navigator.geolocation.getCurrentPosition(
      (p) => {
        if (revision !== locationRevision.current) return;
        setCenter({ lat: p.coords.latitude, lon: p.coords.longitude });
        setNearbyOffset(0);
        setLocating(false);
      },
      (e) => {
        if (revision !== locationRevision.current) return;
        setLocating(false);
        setError(locationFailure(e.code));
      },
      { timeout: 12000, maximumAge: 30000 },
    );
  }
  const heart = (kind: "LINHA" | "PARAGEM", id: string, name: string) => (
    <button
      type="button"
      className={"favorite-heart " + (saved(kind, id) ? "saved" : "")}
      disabled={busy}
      aria-label={
        kind === "LINHA"
          ? t(saved(kind, id) ? "Remover linha favorita" : "Guardar linha favorita")
          : t(saved(kind, id) ? "Remover paragem favorita" : "Guardar paragem favorita")
      }
      aria-pressed={saved(kind, id)}
      onClick={() => void favorite(kind, id, name)}
    >
      <Icon name="heart" />
    </button>
  );
  const pageButtons = (
    n: number,
    count: number,
    hasMore: boolean,
    change: (n: number) => void,
  ) => (
    <div className="network-pager">
      <button
        className="secondary"
        disabled={busy || n === 0}
        onClick={() => change(Math.max(0, n - count))}
      >{t("Anterior")}</button>
      <small>{t("Página ")}{Math.floor(n / count) + 1}</small>
      <button
        className="secondary"
        disabled={busy || !hasMore}
        onClick={() => change(n + count)}
      >{t("Seguinte")}</button>
    </div>
  );
  const lineHeader = pattern ?? lineInfo;
  return (
    <div className="network-panel">
      <header className="network-heading">
        <div>
          <p className="eyebrow">{t("A tua rede")}</p>
          <h1>
            {stop
              ? t("Paragem")
              : line
                ? t("A linha, em detalhe")
                : t("Explorar a rede")}
          </h1>
        </div>
        <div className="network-heading-actions">
          {(line || stopId) && (
            <button type="button" className="secondary" onClick={reset}>
              <Icon name="back" />{t(" Rede")}</button>
          )}
          {onCollapse && (
            <button
              type="button"
              className="planner-toggle"
              aria-label={t("Recolher rede")}
              title={t("Recolher rede")}
              aria-controls="network-content"
              aria-expanded={true}
              onClick={onCollapse}
            >
              <Icon name="panel-close" />
            </button>
          )}
        </div>
      </header>
      {error && (
        <div className="notice error" role="alert">
          <p>{t(error)}</p>
          <button
            className="text-button"
            onClick={() => {
              reset();
              setVersion("");
              setRefresh((n) => n + 1);
            }}
          >{t("Atualizar a rede")}</button>
        </div>
      )}
      {busy && (
        <p className="loading-inline" role="status">{t("A consultar…")}</p>
      )}
      {!line && !stopId && (
        <>
          <label className="network-search">{t("Encontrar na rede")}<input
              type="search"
              value={query}
              onChange={(e) => {
                setQuery(e.target.value);
                setView("all");
              }}
              maxLength={100}
              placeholder={t("Linha, paragem, estação ou operador")}
            />
          </label>
          <div
            className="network-tabs"
            role="group"
            aria-label={t("Explorar a rede")}
          >
            {(
              [
                ["all", t("Linhas e paragens")],
                ["nearby", t("Perto de mim")],
                ["saved", t("Guardados")],
              ] as const
            ).map(([id, label]) => (
              <button
                type="button"
                key={id}
                className={view === id ? "active" : "secondary"}
                aria-pressed={view === id}
                onClick={() => {
                  setView(id);
                  setError("");
                }}
              >
                {t(label)}
              </button>
            ))}
          </div>
          {view === "all" && (
            <>
              <div
                className="network-tabs mode-shortcuts"
                role="group"
                aria-label={t("Meio de transporte")}
              >
                {(
                  [
                    ["ALL", t("Todos")],
                    ["BUS", t("Autocarros")],
                    ["RAIL", t("Comboios")],
                  ] as const
                ).map(([id, label]) => (
                  <button
                    type="button"
                    key={id}
                    aria-pressed={mode === id}
                    className={mode === id ? "active" : "secondary"}
                    onClick={() => {
                      setMode(id);
                      setOffset(0);
                    }}
                  >
                    {t(label)}
                  </button>
                ))}
              </div>
              <button
                type="button"
                className="text-button"
                aria-expanded={filters}
                onClick={() => setFilters((v) => !v)}
              >
                <Icon name="sliders" />{t(" Filtros opcionais")}</button>
              {filters && (
                <div className="network-filter-fields">
                  <label>{t("Operador")}<select
                      value={operator}
                      onChange={(e) => {
                        setOperator(e.target.value);
                        setOffset(0);
                      }}
                    >
                      <option value="">{t("Todos os operadores")}</option>
                      {operators.map((o) => (
                        <option key={o.id_operador} value={o.id_operador}>
                          {o.nome}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>{t("Município")}<select
                      value={municipality}
                      onChange={(e) => {
                        setMunicipality(e.target.value);
                        setOffset(0);
                      }}
                    >
                      <option value="">{t("Todos os municípios")}</option>
                      {municipalities.map(([code, name]) => (
                        <option key={code} value={code}>
                          {name}
                        </option>
                      ))}
                    </select>
                  </label>
                </div>
              )}
              {operator && <details className="service-context" onToggle={e=>setOperatorOpen(e.currentTarget.open)}><summary>{t("Sobre ")}{operators.find(o=>o.id_operador===operator)?.nome || t("o operador")}</summary>
                {operatorError && <p role="status">{t(operatorError)}</p>}
                {!operatorInfo && !operatorError && <p role="status">{t("A consultar o operador…")}</p>}
                {operatorInfo && <><p>{t("Municípios servidos: ")}{operatorInfo.municipios.length ? operatorInfo.municipios.map(m=>municipalities.find(([code])=>code===m.codigo)?.[1] || m.codigo).join(", ") : t("Associação territorial não disponível nesta publicação.")}</p>
                  {operatorWebsite(operatorInfo.website) && <p><a href={operatorWebsite(operatorInfo.website)} target="_blank" rel="noopener noreferrer">{t("Site oficial do operador ↗")}</a></p>}
                  <p>{t("Linhas desta página do operador")}</p><div className="network-results">{operatorInfo.linhas.map(l=><button type="button" className="text-button" key={l.id_linha} onClick={()=>selectLine(l.id_linha)}>{[l.designacao,l.nome].filter(Boolean).join(" · ") || t("Consultar linha")}</button>)}</div>
                  {operatorInfo.linhas.length===100 && <small>{t("Usa a pesquisa da Rede para consultar as restantes linhas.")}</small>}
                </>}
              </details>}
              <div className="network-results">
                {results.map((r) => (
                  <article className="network-result" key={r.tipo + r.id}>
                    <button
                      className="network-result-main"
                      onClick={() =>
                        r.tipo === "LINHA"
                          ? selectLine(r.id)
                          : r.tipo === "PARAGEM"
                            ? selectStop(r.id)
                            : (setOperator(r.id), setQuery(""), setOffset(0))
                      }
                    >
                      <span
                        style={
                          r.tipo === "LINHA"
                            ? badgeColors(r.fonte, r.modo, r.cor_linha)
                            : undefined
                        }
                        className={
                          "route-badge " +
                          (r.modo === "RAIL" ? "rail-chip" : "bus-chip")
                        }
                      >
                        <Icon
                          name={
                            r.tipo === "PARAGEM"
                              ? "pin"
                              : r.tipo === "OPERADOR"
                                ? "region"
                                : r.modo === "RAIL"
                                  ? "train"
                                  : r.modo === "BUS"
                                    ? "bus"
                                    : "route"
                          }
                        />
                        {r.codigo.length <= 10 ? r.codigo : ""}
                      </span>
                      <span>
                        <strong>
                          {r.codigo.length > 10 ? r.codigo : r.nome}
                        </strong>
                        {r.codigo.length > 10 && r.nome !== r.codigo && (
                          <small>{r.nome}</small>
                        )}
                        <small>
                          {r.tipo === "PARAGEM"
                            ? t("Paragem · ")
                            : r.tipo === "OPERADOR"
                              ? t("Operador · ")
                              : ""}
                          {r.descricao}
                          {r.tipo === "LINHA" &&
                            (r.tem_servico_na_data === false ||
                              r.tem_servico_na_data === 0) && (
                              <span className="service-date-note">{t("Sem serviço na data selecionada · disponível noutros dias")}</span>
                            )}
                        </small>
                        {r.modo === "RAIL" &&
                          railService(r.fonte, r.codigo) && (
                            <small>{railService(r.fonte, r.codigo)}</small>
                          )}
                      </span>
                      <Icon name="arrow" />
                    </button>
                    {r.tipo !== "OPERADOR" &&
                      heart(r.tipo, r.id, r.codigo + " " + r.nome)}
                  </article>
                ))}
              </div>
              {!busy && !results.length && (
                <p className="empty-state">{t("Não foram encontrados resultados. Experimenta outro nome ou remove os filtros.")}</p>
              )}
              {pageButtons(offset, 40, more, setOffset)}
            </>
          )}
          {view === "nearby" && (
            <>
              <p>{t("Paragens num raio de 1 km da localização que escolheres.")}</p>
              <button
                className="secondary"
                disabled={locating}
                onClick={locate}
              >
                <Icon name="locate" />
                {locating ? t("A localizar…") : t("Usar a minha localização")}
              </button>
              <div className="nearby-place">
                <PlaceAutocomplete
                  label={t("Zona")}
                  value={place}
                  onChange={(v) => void manualCenter(v)}
                />
              </div>
              {!center ? (
                <p className="empty-state">{t("Autoriza a localização ou seleciona uma zona para começar.")}</p>
              ) : (
                <>
                  <div className="network-results">
                    {nearby.map((s) => (
                      <button
                        key={s.id_paragem}
                        className="network-stop-result"
                        onClick={() => selectStop(s.id_paragem)}
                      >
                        <Icon name="pin" />
                        <span>
                          <strong>{s.nome}</strong>
                          <small>
                            {Math.round(s.distancia_m)} m ·{" "}
                            {s.fonte?.toUpperCase()}
                          </small>
                        </span>
                        <Icon name="arrow" />
                      </button>
                    ))}
                  </div>
                  {!busy && !nearby.length && (
                    <p>{t("Não existem paragens publicadas nesta zona.")}</p>
                  )}
                  {pageButtons(nearbyOffset, 30, nearbyMore, setNearbyOffset)}
                </>
              )}
            </>
          )}
          {view === "saved" &&
            (!account ? (
              <div className="empty-state">
                <h2>{t("A tua rede, guardada")}</h2>
                <p>{t("Inicia sessão para guardar linhas e paragens.")}</p>
                <button onClick={onLogin}>{t("Iniciar sessão")}</button>
              </div>
            ) : favorites.length === 0 ? (
              <div className="empty-state">
                <h2>{t("As tuas ligações habituais")}</h2>
                <p>{t("Toca no coração junto de uma linha ou paragem para a encontrares aqui.")}</p>
              </div>
            ) : (
              <div className="network-results">
                {favorites.map((f) => (
                  <article className="network-result" key={f.id_favorito}>
                    <button
                      className="network-result-main"
                      onClick={() =>
                        f.tipo_favorito === "LINHA"
                          ? selectLine(f.destino)
                          : selectStop(f.destino)
                      }
                    >
                      <Icon
                        name={f.tipo_favorito === "LINHA" ? "bus" : "pin"}
                      />
                      <strong>{f.designacao}</strong>
                    </button>
                    {heart(
                      f.tipo_favorito as "LINHA" | "PARAGEM",
                      f.destino,
                      f.designacao,
                    )}
                  </article>
                ))}
              </div>
            ))}
        </>
      )}
      {stop && (
        <>
          <div className="network-detail-title">
            <Icon name="pin" />
            <h2>{stop.nome}</h2>
            {heart("PARAGEM", stop.id_paragem, stop.nome)}
          </div>
          <div className="button-row">
            <button onClick={() => onUseStop(stop, "origin")}>{t("Partir daqui")}</button>
            <button
              className="secondary"
              onClick={() => onUseStop(stop, "destination")}
            >{t("Ir para aqui")}</button>
          </div>
          <h3>{t("Linhas nesta paragem")}</h3>
          {stop.linhas.length === 0 && (
            <p>{t("Não existem linhas programadas nesta paragem na publicação atual.")}</p>
          )}
          <div className="stop-lines">
            {stop.linhas.map((l) => (
              <button
                key={l.id_linha}
                style={badgeColors(l.fonte, l.modo, l.cor_linha)}
                className={
                  "route-badge " +
                  (l.modo === "RAIL" ? "rail-chip" : "bus-chip")
                }
                onClick={() => selectLine(l.id_linha)}
              >
                {l.designacao}
              </button>
            ))}
          </div>
          <div className="section-heading">
            <h3>{t("Próximas partidas")}</h3>
            <button
              className="text-button"
              onClick={() => {
                setCursor("");
                setStopFollowNow(true);
                setStopWhen(lisbonInput());
                setAt(new Date().toISOString());
              }}
            >{t("Agora")}</button>
          </div>
          <label>{t("Partidas a partir de (hora de Portugal)")}<input
              type="datetime-local"
              min={currentDay + "T00:00"}
              value={stopWhen}
              onChange={(e) => {
                const value = e.target.value;
                setStopWhen(value);
                setStopFollowNow(false);
                if (value.slice(0, 10) < today()) return;
                const instant = lisbonInstant(value);
                if (!instant) return;
                setCursor("");
                setAt(instant);
              }}
            />
          </label>
          {!validStopWhen && (
            <p className="hint" role="alert">{t("Indica uma data a partir de hoje e uma hora válida em Portugal.")}</p>
          )}
          <div className="departure-list">
            {(validStopWhen ? departures : []).map((d, i) => {
              const effective =
                d.tempo_real && d.partida
                  ? d.partida
                  : d.partida_programada || d.partida;
              const countdown =
                stopFollowNow && !cursor && !d.cancelada
                  ? departureCountdown(effective, countdownNow)
                  : undefined;
              return (
                <article
                  key={i}
                  className={
                    "departure-row " + (d.cancelada ? "cancelled" : "")
                  }
                >
                  <div>
                    <strong>
                      {d.linha} · {d.destino || t("Destino não comunicado")}
                    </strong>
                    <small>{d.operador}</small>
                  </div>
                  <div>
                    <strong>{countdown ?? clock(effective)}</strong>
                    {countdown && <small>{clock(effective)}</small>}
                    {d.tempo_real &&
                      d.partida_programada &&
                      clock(d.partida_programada) !== clock(effective) && (
                        <small>{t("Programado: ")}{clock(d.partida_programada)}</small>
                      )}
                    <small>
                      {d.cancelada
                        ? t("Cancelada")
                        : d.tempo_real
                          ? t("Previsão em tempo real")
                          : t("Programado")}
                    </small>
                  </div>
                  {d.id_linha && (
                    <button
                      className="text-button"
                      aria-label={t("Abrir linha ") + d.linha}
                      onClick={() => selectLine(d.id_linha!)}
                    >
                      <Icon name="arrow" />
                    </button>
                  )}
                </article>
              );
            })}
          </div>
          {!busy && !departures.length && (
            <p>{t("Sem partidas disponíveis neste momento. Consulta os horários na linha.")}</p>
          )}
          <div className="button-row">
            <button
              className="secondary"
              disabled={busy || !nextCursor || !validStopWhen}
              onClick={() => setCursor(nextCursor)}
            >{t("Mais partidas")}</button>
          </div>
        </>
      )}
      {line && (
        <>
          <div className="network-detail-title">
            <span
              style={
                lineHeader
                  ? badgeColors(lineHeader.fonte, lineHeader.modo, lineHeader.cor_linha)
                  : undefined
              }
              className={
                "route-badge " +
                (lineHeader?.modo === "RAIL" ? "rail-chip" : "bus-chip")
              }
            >
              {lineHeader?.modo === "RAIL" && <Icon name="train" />}
              {lineHeader?.designacao || (lineHeader?.modo === "RAIL" ? "" : t("Linha"))}
            </span>
            <div>
              <h2>{lineHeader?.nome || (lineLoading ? t("A consultar a linha…") : t("Linha selecionada"))}</h2>
              <small>{lineHeader?.operador}</small>
              {lineHeader?.modo === "RAIL" &&
                railService(lineHeader.fonte, lineHeader.designacao) && (
                  <small>
                    {railService(lineHeader.fonte, lineHeader.designacao)}
                  </small>
                )}
              {lineHeader?.fonte === "cp" && (
                <small>{t("Horários e estações no troço regional publicado.")}</small>
              )}
            </div>
            {lineHeader &&
              heart(
                "LINHA",
                line,
                (lineHeader.designacao + " " + lineHeader.nome).trim(),
              )}
          </div>
          <details className="service-context" open={serviceOpen} onToggle={e=>setServiceOpen(e.currentTarget.open)}><summary>{t("Informação de serviço desta linha")}</summary>
            {serviceOpen && visible && <ServicePanel line={line} date={date} dataset={version} />}
          </details>
          <div className="network-time-filter">
          <label>{t("Data")}<input
              type="date"
              required
              min={currentDay}
              value={date}
              onChange={(e) => {
                if (e.target.value && e.target.value >= today()) {
                  setDate(e.target.value);
                  setFromTime(
                    e.target.value === today()
                      ? formatClock(new Date())
                      : "00:00",
                  );

                  setFollowNow(e.target.value === today());
                  setScheduleOffset(0);
                  setVariantOffset(0);
                }
              }}
            />
          </label>
                <label>{t("Partidas a partir das")}<input
                    type="time"
                    required
                    value={fromTime}
                    onChange={(e) => {
                      if (e.target.value) {
                        setFollowNow(false);
                        setFromTime(e.target.value);
                        setScheduleOffset(0);
                      }
                    }}
                  />
                </label>
                <button
                  className="secondary"
                  type="button"
                  onClick={() => {
                    setDate(today());
                    setFromTime(formatClock(new Date()));
                    setFollowNow(true);
                    setScheduleOffset(0);
                    setVariantOffset(0);
                  }}
                >{t("Agora")}</button>
          </div>
          {variants.length === 1 && !moreVariants && variantOffset === 0 ? (
            <div className="single-pattern">
              <small>{t("Sentido e percurso")}</small>
              <strong>
                {variantLabel(variants[0], pattern?.fonte === "cp")}
              </strong>
            </div>
          ) : (
            variants.length > 0 && (
              <details className="variant-picker">
                <summary>
                  <span>{t("Sentido e percurso")}</span>
                  <strong>
                    {variantLabel(
                      variants.find((v) => v.id_viagem === trip) ?? variants[0],
                      pattern?.fonte === "cp",
                    )}
                  </strong>
                </summary>
                <div
                  className="variant-choices"
                  role="group"
                  aria-label={t("Percursos disponíveis")}
                >
                  {variants.map((v) => (
                    <button
                      type="button"
                      key={v.id_viagem}
                      aria-pressed={trip === v.id_viagem}
                      onClick={(event) => {
                        setSelectedDeparture(null);
                        setTrip(v.id_viagem);
                        event.currentTarget.closest("details")!.open = false;
                      }}
                    >
                      <strong>
                        {
                          variantLabel(v, pattern?.fonte === "cp").split(
                            " · ",
                          )[0]
                        }
                      </strong>
                      <small>
                        {variantLabel(v, pattern?.fonte === "cp")
                          .split(" · ")
                          .slice(1)
                          .join(" · ")}
                      </small>
                    </button>
                  ))}
                </div>
              </details>
            )
          )}

          {moreVariants || variantOffset > 0
            ? pageButtons(variantOffset, 50, moreVariants, setVariantOffset)
            : null}
          {!variantsLoading && !error && variants.length === 0 && (
            <p role="status">{tab === "departures"
              ? t("Sem próximas partidas para a data e hora escolhidas. Consulta Percurso ou altera a data e hora.")
              : t("Sem percursos disponíveis na data selecionada.")}</p>
          )}
          <div
            className="network-tabs"
            role="group"
            aria-label={t("Detalhe da linha")}
          >
            {(
              [
                ["departures", t("Partidas")],
                ["route", t("Percurso")],
              ] as const
            ).map(([id, label]) => (
              <button
                key={id}
                className={tab === id ? "active" : "secondary"}
                aria-pressed={tab === id}
                onClick={() => setTab(id)}
              >
                {t(label)}
              </button>
            ))}
          </div>
          {pattern && pattern.geometria.length < 2 && (
            <p className="hint" role="status">{t("Traçado geográfico indisponível nesta publicação. O mapa mostra apenas as paragens; consulta o percurso pela lista.")}</p>
          )}
          {tab === "route" && (<>
            {selectedDeparture && <p className="hint">{t("Partida de ")}{selectedDeparture.partida_programada ? formatClock(selectedDeparture.partida_programada) : formatServiceTime(selectedDeparture.hora)}{t(" · dia de serviço ")}{new Date(selectedDeparture.data_servico + "T12:00:00").toLocaleDateString(passengerLocale())}{t(" · horários programados em cada paragem")}</p>}
            <ol className="stop-timeline">
              {pattern?.paragens.map((s) => (
                <li key={s.ordem}>
                  <button
                    className="text-button"
                    onClick={() => selectStop(s.id_paragem)}
                  >
                    {s.nome}
                  </button>
                  {selectedDeparture && <small>{tripPassageTime(
                    s.partida_segundos ?? s.chegada_segundos,
                    selectedDeparture.partida_segundos,
                    selectedDeparture.partida_programada,
                    selectedDeparture.data_servico,
                  )}</small>}
                </li>
              ))}
            </ol>
          </>)}
          {tab === "departures" && pattern && (
            <>
              <label>{t("Paragem")}<select
                  value={scheduleStop}
                  onChange={(e) => {
                    setScheduleStop(e.target.value);
                    setScheduleOffset(0);
                  }}
                >
                  {[
                    ...new Map(
                      pattern?.paragens.map((s) => [s.id_paragem, s]) ?? [],
                    ).values(),
                  ].map((s) => (
                    <option value={s.id_paragem} key={s.id_paragem}>
                      {s.nome}
                    </option>
                  ))}
                </select>
              </label>
              {schedule.length > 0 && (
                <p className="hint">{t("Horários do sentido selecionado ·")}{" "}
                  {pattern?.paragens.find((s) => s.id_paragem === scheduleStop)
                    ?.nome ?? schedule[0].nome_paragem}
                </p>
              )}
              <p className="hint">
                {followNow
                  ? t("A acompanhar a hora atual. ")
                  : t("A partir da hora escolhida. ")}{t("Filtro pelo horário programado; previsão RT quando comunicada para a mesma partida.")}</p>
              <div className="departure-list scheduled-departures">
                {schedule.map((s, i) => (
                  <article className="departure-row" key={i}>
                    <strong>
                      {s.partida_programada
                        ? formatClock(s.partida_programada)
                        : formatServiceTime(s.hora)}
                    </strong>
                    <span>
                      {s.destino === pattern?.destino ? t("Partida do sentido selecionado") : s.destino || t("Destino não identificado")}
                      {s.estado_rt === "CANCELADA" ? (
                        <small>{t("Cancelada")}</small>
                      ) : s.estado_rt === "SUPRIMIDA" ? (
                        <small>{t("Paragem suprimida")}</small>
                      ) : s.previsao ? (
                        <small>{t("Previsão RT · ")}{clock(s.previsao)}</small>
                      ) : null}
                    </span>
                    <button className="text-button" onClick={() => { setSelectedDeparture(s); setTab("route"); }}>{t("Ver esta partida")}</button>
                  </article>
                ))}
              </div>
              {!busy && !schedule.length && (
                <p>{t("Sem partidas programadas a partir da hora escolhida para esta paragem, sentido e data.")}</p>
              )}
              {pageButtons(
                scheduleOffset,
                20,
                schedule.length === 20,
                setScheduleOffset,
              )}
              <p className="hint">{t("Horas locais de Portugal continental. Inclui serviços do dia anterior que passam depois da meia-noite.")}</p>
            </>
          )}
        </>
      )}
    </div>
  );
}
