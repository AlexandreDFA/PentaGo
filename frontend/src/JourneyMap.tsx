import { t } from "./i18n";
import {
  prepareVehicleMotion,
  queueVehicleMotion,
  motionDistance,
  motionPoint,
  type VehicleMotion,
  type MotionPoint,
} from "./vehicleMotion";
import { routeColor } from "./operatorColors";
import { formatClock, formatServiceTime } from "./timeFormat";
import { useEffect, useRef, useState } from "react";
import * as maplibregl from "maplibre-gl";
import type { GeoJSONSource } from "maplibre-gl";
import polyline from "@mapbox/polyline";
import type { FeatureCollection, LineString } from "geojson";
import type { NetworkMapRoute } from "./TransportPanel";
import type { Journey } from "./journeyTypes";
import { api } from "./http";
import { Icon } from "./Brand";
import { sheetHeights } from "./MobileSheetControls";
import {
  addVehicleIcons,
  emptyPoints,
  pointData,
  scheduledPointData,
  regionalView,
  regionalPadding,
  setOverlay,
  bufferedArea,
  coversArea,
  retainVisibleStops,
  type MapArea,
} from "./mapOverlays";
import "maplibre-gl/dist/maplibre-gl.css";
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url";
import { satelliteSource } from "./satellite";
maplibregl.setWorkerUrl(workerUrl);

/** The canvas stays full-size on mobile. Frame explicit map actions in the
 * part not covered by the planner, without resizing or moving during a drag. */
function mobileMapCover(node: HTMLElement) {
  if (!window.matchMedia("(max-width: 800px)").matches) return 0;
  const shell = node.closest<HTMLElement>(
    '.app-shell[data-page="viagens"], .app-shell[data-page="transportes"][data-network-map="true"]',
  );
  if (!shell) return 0;
  const anchors = sheetHeights(node.clientHeight);
  // Always frame journeys for the map-visible, collapsed position. The full
  // sheet hides the map, so fitting to its tiny remaining strip is incorrect.
  const covered = anchors[0];
  // Leave a valid camera viewport even if the form covers almost all of it.
  return Math.min(covered, Math.max(0, node.clientHeight - 96));
}
function fitPadding(node: HTMLElement, preferred: number) {
  const covered = mobileMapCover(node);
  const pad = Math.min(
    preferred,
    Math.max(
      0,
      Math.floor(Math.min(node.clientWidth, node.clientHeight - covered) / 4),
    ),
  );
  return covered
    ? { top: pad, bottom: pad + covered, left: pad, right: pad }
    : pad;
}
function routePadding(map: maplibregl.Map, preferred: number) {
  return fitPadding(map.getContainer(), preferred);
}
function overviewPadding(node: HTMLElement) {
  return mobileMapCover(node)
    ? fitPadding(node, 36)
    : node.clientHeight < 220
      ? fitPadding(node, 24)
      : regionalPadding;
}

export function JourneyMap({
  journey,
  dataset,
  onPick,
  position,
  visible = true,
  network,
  sheetPosition,
  dark = false,
  sources,
  onStop,
}: {
  journey: Journey | null;
  network?: NetworkMapRoute | null;
  sheetPosition?: "collapsed" | "expanded";
  dark?: boolean;
  sources: string[];
  onStop?: (id: string) => void;
  dataset?: string;
  visible?: boolean;
  position?: { lat: number; lon: number; accuracy: number } | null;
  onPick?: (lat: number, lon: number) => void;
}) {
  const container = useRef<HTMLDivElement>(null),
    instance = useRef<maplibregl.Map | null>(null);
  const activeDataset = journey?.versao_dados ?? dataset;
  const lineFilter = network?.lineId;
  const lineSource = network?.source;
  const visibleRef = useRef(visible);
  visibleRef.current = visible;
  const closeVehicle = useRef<(() => void) | null>(null);
  const followVehicle = useRef<
    ((data: ReturnType<typeof emptyPoints>) => void) | null
  >(null);
  const stopPicker = useRef(onStop);
  stopPicker.current = onStop;
  const lastNetworkFit = useRef("");
  const picker = useRef(onPick);
  picker.current = onPick;
  const [error, setError] = useState("");
  const [resourceError, setResourceError] = useState("");
  const mapWarning = error || resourceError;
  const [mapReady, setMapReady] = useState(false);
  const tools = useRef<HTMLDivElement>(null);
  const [mapMenu, setMapMenu] = useState<"layers" | null>(null);
  const [focused, setFocused] = useState<{
    title: string;
    operator: string;
    timing: string;
    gps: string;
    stop: string;
    note: string;
    nextStops?: {
      ordem: number;
      nome: string;
      programado_segundos?: number;
      previsao?: string;
      estado: string;
    }[];
  } | null>(null);
  const [vehicleDetailsOpen, setVehicleDetailsOpen] = useState(false);
  function closeAttribution() {
    const summary = container.current
      ?.querySelector<HTMLDetailsElement>(
        ".maplibregl-ctrl-attrib.maplibregl-compact-show",
      )
      ?.querySelector<HTMLElement>("summary");
    summary?.click();
  }
  useEffect(() => {
    if (!mapMenu) return;
    const outside = (event: PointerEvent) => {
      const target = event.target as HTMLElement;
      if (
        !tools.current?.contains(target) &&
        !target.closest?.(".map-menu-dismiss")
      )
        setMapMenu(null);
    };
    document.addEventListener("pointerdown", outside, true);
    return () => document.removeEventListener("pointerdown", outside, true);
  }, [mapMenu]);
  useEffect(() => {
    if (!visible || sheetPosition === "expanded") {
      setMapMenu(null);
      closeAttribution();
    }
  }, [visible, sheetPosition]);
  useEffect(() => {
    if (!visible) return;
    const closeOutsideAttribution = (event: PointerEvent) => {
      const target = event.target as HTMLElement;
      if (!target.closest?.(".maplibregl-ctrl-attrib")) closeAttribution();
    };
    document.addEventListener("pointerdown", closeOutsideAttribution, true);
    return () =>
      document.removeEventListener(
        "pointerdown",
        closeOutsideAttribution,
        true,
      );
  }, [visible]);
  const regionBounds: [[number, number], [number, number]] = [
    [-9.08, 41.19],
    [-7.99, 41.96],
  ];
  const [stopsVisible, setStopsVisible] = useState(true);
  const [liveVisible, setLiveVisible] = useState(true);
  const [scheduledVisible, setScheduledVisible] = useState(false);
  const [satellite, setSatellite] = useState(false);
  const [satelliteLoading, setSatelliteLoading] = useState(false);
  const [satelliteError, setSatelliteError] = useState("");
  const [scheduledStatus, setScheduledStatus] = useState("");
  const [stopStatus, setStopStatus] = useState("");
  const [liveStatus, setLiveStatus] = useState("");
  useEffect(() => {
    if (!container.current || !activeDataset) return;
    let map: maplibregl.Map;
    const tileRetryTimers = new Set<number>();
    setError("");
    setResourceError("");
    setMapReady(false);
    try {
      map = new maplibregl.Map({
        container: container.current,
        bounds: regionalView,
        fitBoundsOptions: {
          padding: overviewPadding(container.current),
          maxZoom: 10,
        },
        maxBounds: regionBounds,
        minZoom: 8,
        maxZoom: 19,
        renderWorldCopies: false,
        attributionControl: { compact: true },
        locale: {
          "AttributionControl.ToggleAttribution": t("Atribuição cartográfica"),
          "NavigationControl.ZoomIn": t("Aumentar zoom"),
          "NavigationControl.ZoomOut": t("Diminuir zoom"),
          "NavigationControl.ResetBearing": t("Repor orientação"),
        },
        style: dark
          ? "https://tiles.openfreemap.org/styles/dark"
          : "https://tiles.openfreemap.org/styles/liberty",
      });
      map.addControl(new maplibregl.NavigationControl(), "top-right");
      map.on("load", () => {
        if (dark) {
          for (const [id, color] of [
            ["highway_path", "#475965"],
            ["highway_minor", "#394c59"],
            ["highway_major_inner", "#506674"],
            ["highway_motorway_inner", "#788d99"],
          ] as const)
            if (map.getLayer(id)) map.setPaintProperty(id, "line-color", color);
          for (const layer of map.getStyle().layers ?? [])
            if (layer.type === "symbol" && layer.layout?.["text-field"]) {
              map.setPaintProperty(layer.id, "text-color", "#dce8ee");
              map.setPaintProperty(layer.id, "text-halo-color", "#16222b");
            }
        }
        closeAttribution();
        map.addSource("satellite", satelliteSource);
        map.addLayer({ id: "satellite", type: "raster", source: "satellite", layout: { visibility: "none" }, paint: { "raster-opacity": 0.001, "raster-opacity-transition": { duration: 300 }, "raster-fade-duration": 0 } });
        const attribution = container.current?.querySelector(
          ".maplibregl-ctrl-attrib summary",
        );
        attribution?.addEventListener("click", () => setMapMenu(null));
        map.addSource("vehicle-route", {
          type: "geojson",
          data: { type: "FeatureCollection", features: [] },
        });
        map.addLayer({
          id: "vehicle-route-halo",
          type: "line",
          source: "vehicle-route",
          layout: { "line-join": "round", "line-cap": "round" },
          paint: { "line-color": "#ffffff", "line-width": 7 },
        });
        map.addLayer({
          id: "vehicle-route-line",
          type: "line",
          source: "vehicle-route",
          layout: { "line-join": "round", "line-cap": "round" },
          paint: { "line-color": "#b36a12", "line-width": 4 },
        });
        map.addSource("network-stops", {
          type: "geojson",
          data: emptyPoints(),
        });
        map.addLayer({
          id: "network-stops",
          type: "circle",
          source: "network-stops",
          minzoom: 13,
          paint: {
            "circle-radius": 4,
            "circle-color": "#ffffff",
            "circle-stroke-width": 1.8,
            "circle-stroke-color": "#006B83",
          },
        });
        addVehicleIcons(map);
        map.addSource("live-vehicles", {
          type: "geojson",
          data: emptyPoints(),
          cluster: true,
          clusterRadius: 40,
          clusterMaxZoom: 11,
        });
        map.addLayer({
          id: "live-clusters",
          type: "symbol",
          source: "live-vehicles",
          maxzoom: 12,
          filter: ["has", "point_count"],
          layout: {
            "icon-image": "live-cluster",
            "icon-allow-overlap": true,
            "icon-ignore-placement": true,
            "icon-size": 0.7,
          },
        });
        map.addLayer({
          id: "live-overview",
          type: "symbol",
          source: "live-vehicles",
          maxzoom: 12,
          filter: ["!", ["has", "point_count"]],
          layout: {
            "icon-image": ["get", "icon"],
            "icon-allow-overlap": true,
            "icon-ignore-placement": true,
            "icon-size": 0.4,
          },
        });
        // Animate a separate, unclustered source: do not rebuild cluster indexes on every frame.
        map.addSource("live-detail", { type: "geojson", data: emptyPoints() });
        map.addLayer({
          id: "live-vehicles",
          type: "symbol",
          source: "live-detail",
          minzoom: 12,
          layout: {
            "icon-image": ["get", "icon"],
            "icon-allow-overlap": true,
            "icon-ignore-placement": true,
            "icon-size": [
              "interpolate",
              ["linear"],
              ["zoom"],
              12,
              0.43,
              16,
              0.6,
              20,
              0.7,
            ],
          },
        });
        map.addSource("scheduled-vehicles", {
          type: "geojson",
          data: emptyPoints(),
        });
        map.addLayer({
          id: "scheduled-vehicles",
          type: "symbol",
          source: "scheduled-vehicles",
          layout: {
            "icon-image": "scheduled-bus",
            "icon-allow-overlap": true,
            "icon-size": 0.6,
          },
        });
        map.on("click", "scheduled-vehicles", (e) => {
          if (picker.current) return;
          const feature = e.features?.[0];
          if (!feature || feature.geometry.type !== "Point") return;
          const coords = feature.geometry.coordinates;
          new maplibregl.Popup({ offset: 16 })
            .setLngLat([coords[0], coords[1]])
            .setText(
              t("Posição programada estimada · {0} · Sem GPS e sem pontualidade confirmada", String(feature.properties?.destino ?? "")),
            )
            .addTo(map);
        });
        map.addSource("focused-vehicle", {
          type: "geojson",
          data: emptyPoints(),
        });
        map.addLayer({
          id: "focused-vehicle",
          type: "symbol",
          source: "focused-vehicle",
          layout: {
            "icon-image": ["get", "icon"],
            "icon-allow-overlap": true,
            "icon-ignore-placement": true,
            "icon-size": 0.64,
          },
        });
        map.on("mouseenter", "live-clusters", () => {
          map.getCanvas().style.cursor = "pointer";
        });
        map.on("mouseleave", "live-clusters", () => {
          map.getCanvas().style.cursor = "";
        });
        map.on("click", "live-clusters", (e) => {
          if (picker.current) return;
          const feature = e.features?.[0];
          if (!feature || feature.geometry.type !== "Point") return;
          const [lon, lat] = feature.geometry.coordinates;
          const count = Number(feature.properties?.point_count);
          new maplibregl.Popup({ offset: 15 })
            .setLngLat([lon, lat])
            .setText(t("{0} veículos com GPS nesta zona", count))
            .addTo(map);
          map.easeTo({
            center: [lon, lat],
            zoom: Math.min(16, map.getZoom() + 2),
            duration: 400,
          });
        });
        for (const id of ["network-stops", "live-vehicles", "live-overview"]) {
          map.on("mouseenter", id, () => {
            map.getCanvas().style.cursor = "pointer";
          });
          map.on("mouseleave", id, () => {
            map.getCanvas().style.cursor = "";
          });
          map.on("click", id, (e) => {
            if (picker.current) return;
            const feature = e.features?.[0];
            if (!feature || feature.geometry.type !== "Point") return;
            const info = feature.properties;
            const name = String(info?.nome ?? t("Paragem"));
            const source = String(info?.fonte ?? "");
            const stamp =
              id !== "network-stops" && info?.timestamp
                ? t(" · GPS às {0}", formatClock(Number(info.timestamp) * 1000))
                : "";
            const [lon, lat] = feature.geometry.coordinates;
            const trip =
              id !== "network-stops" && info?.id_viagem
                ? ` · Viagem ${String(info.id_viagem)}`
                : "";
            if (
              id === "network-stops" &&
              map.queryRenderedFeatures(e.point, {
                layers: [
                  "live-vehicles",
                  "live-overview",
                  "live-clusters",
                  "scheduled-vehicles",
                ],
              }).length
            )
              return;
            if (
              id === "network-stops" &&
              map.getLayer("selected-network-stops") &&
              map.queryRenderedFeatures(e.point, {
                layers: ["selected-network-stops"],
              }).length
            )
              return;
            closeVehicle.current?.();
            if (
              id === "network-stops" &&
              info?.id_paragem &&
              stopPicker.current
            ) {
              stopPicker.current(String(info.id_paragem));
              return;
            }
            if (
              id === "network-stops" ||
              !source ||
              !info?.id_veiculo ||
              !info?.id_viagem
            ) {
              new maplibregl.Popup({ offset: 16 })
                .setLngLat([lon, lat])
                .setText(
                  name +
                    (source ? ` · ${source.toUpperCase()}` : "") +
                    trip +
                    stamp,
                )
                .addTo(map);
              return;
            }
            const layers = [
              "network-stops",
              "live-clusters",
              "live-overview",
              "live-vehicles",
              "scheduled-vehicles",
              "journey-transit",
              "journey-transit-halo",
              "journey-walk",
              "selected-network-route",
              "selected-network-halo",
              "selected-network-stops",
            ].filter((layer) => map.getLayer(layer));
            const previousVisibility = layers.map(
              (layer) =>
                [
                  layer,
                  map.getLayoutProperty(layer, "visibility") ?? "visible",
                ] as const,
            );
            for (const layer of layers)
              map.setLayoutProperty(layer, "visibility", "none");
            setOverlay(map, "focused-vehicle", {
              type: "FeatureCollection",
              features: [
                {
                  type: "Feature",
                  geometry: { type: "Point", coordinates: [lon, lat] },
                  properties: info ?? {},
                },
              ],
            });
            setVehicleDetailsOpen(false);
            setFocused({
              title: t("A consultar o serviço…"),
              operator: source.toUpperCase(),
              timing: "",
              gps: "",
              stop: "",
              note: "",
            });
            let stopped = false,
              timer: number | undefined,
              controller: AbortController | undefined,
              hasRoute = false,
              routeAvailable = false,
              fitted = false;
            let motionFrame: number | undefined;
            let motionRoute: MotionPoint[] = [];
            let motionReliable = false;
            let motionServiceDay = "";
            let latestPoint:
              ReturnType<typeof emptyPoints>["features"][number] | undefined;
            let motionPlans: VehicleMotion[] = [];
            let priorPoint: typeof latestPoint;
            let plannedStamp = -1;
            const animatePosition = () => {
              if (stopped) return;
              const observed = latestPoint;
              if (observed) {
                const properties = observed.properties ?? {},
                  stamp = Number(properties.timestamp),
                  now = Date.now() / 1000;
                if (stamp !== plannedStamp) {
                  const nextPlan =
                    motionReliable &&
                    properties.data_servico === motionServiceDay &&
                    /^\d{8}$/.test(motionServiceDay)
                      ? prepareVehicleMotion(
                          motionRoute,
                          {
                            point: observed.geometry.coordinates as MotionPoint,
                            timestamp: stamp,
                          },
                          now,
                          priorPoint && properties.data_servico === priorPoint.properties?.data_servico
                            ? {
                                point: priorPoint.geometry.coordinates as MotionPoint,
                                timestamp: Number(priorPoint.properties?.timestamp),
                              }
                            : undefined,
                        )
                      : null;
                  motionPlans = nextPlan ? queueVehicleMotion(motionPlans, nextPlan, now) : [];
                  plannedStamp = stamp;
                }
                while (motionPlans.length > 1 && now >= motionPlans[0].receivedAt + motionPlans[0].duration)
                  motionPlans.shift();
                const motionPlan = motionPlans[0];
                const distance = motionPlan
                  ? motionDistance(motionPlan, now)
                  : null;
                const estimated = motionPlan != null && distance != null;
                const feature = estimated
                  ? {
                      ...observed,
                      geometry: {
                        type: "Point" as const,
                        coordinates: motionPoint(
                          motionPlan!,
                          distance!,
                        ),
                      },
                      properties: { ...properties, posicao_estimada: true },
                    }
                  : observed;
                if (now - stamp < 90) {
                  setOverlay(map, "focused-vehicle", {
                    type: "FeatureCollection",
                    features: [feature],
                  });
                  const label =
                    (estimated
                      ? t("Posição interpolada · Último GPS às ")
                      : t("GPS confirmado às ")) + formatClock(stamp * 1000);
                  setFocused((old) =>
                    old && old.gps !== label ? { ...old, gps: label } : old,
                  );
                } else {
                  setOverlay(map, "focused-vehicle", emptyPoints());
                }
              }
              motionFrame = window.requestAnimationFrame(animatePosition);
            };
            let knownStops: { ordem: number; nome: string }[] = [];
            const clearRoute = () =>
              (
                map.getSource("vehicle-route") as GeoJSONSource | undefined
              )?.setData({ type: "FeatureCollection", features: [] });
            const close = () => {
              if (stopped) return;
              stopped = true;
              controller?.abort();
              window.clearTimeout(timer);
              if (motionFrame !== undefined)
                window.cancelAnimationFrame(motionFrame);
              clearRoute();
              setOverlay(map, "focused-vehicle", emptyPoints());
              for (const [layer, visibility] of previousVisibility)
                if (map.getLayer(layer))
                  map.setLayoutProperty(layer, "visibility", visibility);
              if (closeVehicle.current === close) {
                closeVehicle.current = null;
                followVehicle.current = null;
                setVehicleDetailsOpen(false);
                setFocused(null);
              }
            };
            closeVehicle.current = close;
            followVehicle.current = (data) => {
              const found = data.features.find(
                (f) =>
                  f.properties?.fonte === source &&
                  f.properties?.id_veiculo === String(info.id_veiculo) &&
                  f.properties?.id_viagem === String(info.id_viagem),
              );
              if (!found) {
                close();
                return;
              }
              if (latestPoint && Number(found.properties?.timestamp) <= Number(latestPoint.properties?.timestamp))
                return;
              priorPoint = latestPoint;
              latestPoint = found;
              if (motionFrame === undefined) animatePosition();
            };
            const refresh = async () => {
              if (
                !visibleRef.current ||
                document.visibilityState !== "visible"
              ) {
                if (!stopped) timer = window.setTimeout(refresh, 10000);
                return;
              }
              controller = new AbortController();
              const q = new URLSearchParams({
                fonte: source,
                id: String(info.id_veiculo),
                viagem: String(info.id_viagem),
                dataset: activeDataset,
                incluir_percurso: String(!hasRoute),
              });
              try {
                const d = await api(
                  `/api/p5/posicoes/detalhe?${q}`,
                  { signal: controller.signal },
                  8000,
                );
                if (stopped) return;
                if (motionServiceDay !== String(d.data_servico ?? "")) {
                  motionPlans = [];
                  plannedStamp = -1;
                }
                motionServiceDay = String(d.data_servico ?? "");
                if (d.estado !== "OK") {
                  motionReliable = false;
                  motionPlans = [];
                  clearRoute();
                  hasRoute = false;
                  setFocused({
                    title: t("Serviço indisponível"),
                    operator: source.toUpperCase(),
                    timing: "",
                    gps: "",
                    stop: "",
                    note: t("Não foi possível confirmar a viagem atual."),
                  });
                  return;
                }
                const delta = Number(d.atraso_segundos);
                const minutes = Math.abs(delta) / 60;
                const diff =
                  minutes < 1
                    ? `${Math.abs(delta)} s`
                    : `${Math.round(minutes)} min`;
                const timing =
                  d.estado_horario === "A_HORAS"
                    ? t("Pontual")
                    : d.estado_horario === "ATRASADO"
                      ? t("{0} de atraso", diff)
                      : d.estado_horario === "ADIANTADO"
                        ? `${diff} adiantado`
                        : d.estado_horario === "CANCELADO"
                          ? t("Serviço cancelado")
                          : t("Sem informação de pontualidade");
                if (!hasRoute) {
                  motionRoute = Array.isArray(d.geometria) ? d.geometria : [];
                  motionReliable =
                    d.horario_fixo === true && motionRoute.length > 1;
                  plannedStamp = -1;
                  const coordinates = Array.isArray(d.geometria)
                    ? d.geometria
                    : [];
                  const valid =
                    coordinates.length > 1 &&
                    coordinates.every(
                      (c: unknown) =>
                        Array.isArray(c) &&
                        c.length === 2 &&
                        c.every(Number.isFinite) &&
                        Math.abs(c[0]) <= 180 &&
                        Math.abs(c[1]) <= 90,
                    );
                  const features: FeatureCollection<LineString> = {
                    type: "FeatureCollection",
                    features: valid
                      ? [
                          {
                            type: "Feature",
                            properties: {},
                            geometry: { type: "LineString", coordinates },
                          },
                        ]
                      : [],
                  };
                  (
                    map.getSource("vehicle-route") as GeoJSONSource | undefined
                  )?.setData(features);
                  hasRoute = true;
                  routeAvailable = valid;
                  knownStops = Array.isArray(d.paragens) ? d.paragens : [];
                  if (valid && !fitted) {
                    const bounds = new maplibregl.LngLatBounds();
                    for (const c of coordinates) bounds.extend([c[0], c[1]]);
                    map.fitBounds(bounds, {
                      padding: routePadding(map, 90),
                      maxZoom: 15,
                      duration: 450,
                    });
                    fitted = true;
                  }
                }
                const stop = knownStops.find(
                  (s) => s.ordem === d.ordem_paragem,
                );
                setFocused({
                  title:
                    [d.linha, d.destino || d.nome_linha]
                      .filter(Boolean)
                      .join(" · ") || t("Autocarro"),
                  operator: String(d.operador || source.toUpperCase()),
                  timing,
                  gps: d.gps_timestamp
                    ? t("GPS às {0}", formatClock(Number(d.gps_timestamp) * 1000))
                    : "",
                  stop: stop?.nome ?? "",
                  nextStops: Array.isArray(d.proximas_paragens)
                    ? d.proximas_paragens
                    : [],
                  note: [
                    routeAvailable
                      ? t("Percurso programado")
                      : t("Percurso indisponível"),
                    d.estado_horario === "SEM_DADOS"
                      ? d.motivo_horario === "FEED_INDISPONIVEL"
                        ? t("Horários em tempo real indisponíveis")
                        : d.motivo_horario === "SEM_ATRASO_EXPLICITO"
                          ? t("O operador não comunicou atraso para este ponto")
                          : d.motivo_horario ===
                              "SEM_ATUALIZACAO_CORRESPONDENTE"
                            ? t("Sem atualização correspondente desta viagem")
                            : d.motivo_horario === "ATUALIZACAO_AMBIGUA"
                              ? t("Atualizações incompatíveis")
                              : ""
                      : "",
                  ]
                    .filter(Boolean)
                    .join(" · "),
                });
              } catch {
                if (!stopped) {
                  motionReliable = false;
                  motionPlans = [];
                  clearRoute();
                  hasRoute = false;
                  setFocused({
                    title: t("Serviço indisponível"),
                    operator: source.toUpperCase(),
                    timing: "",
                    gps: "",
                    stop: "",
                    note: t("Tenta novamente dentro de instantes."),
                  });
                }
              } finally {
                if (!stopped) timer = window.setTimeout(refresh, 10000);
              }
            };
            void refresh();
          });
        }
        setMapReady(true);
      });
      instance.current = map;
      map.on("click", (e) => picker.current?.(e.lngLat.lat, e.lngLat.lng));
      // A failed request is current only until that same source/tile recovers.
      // Do not clear on idle: MapLibre also considers failed tiles settled.
      const failures = new Set<string>();
      const retried = new Set<string>();
      const failureKey = (event: {
        sourceId?: string;
        tile?: { tileID?: { key: string } };
      }) =>
        event.sourceId
          ? event.sourceId + ":" + (event.tile?.tileID?.key ?? "metadata")
          : null;
      map.on("error", (event) => {
        if (
          instance.current !== map ||
          (event.error as { name?: string })?.name === "AbortError"
        )
          return;
        const detail = event as typeof event & {
          sourceId?: string;
          tile?: {
            tileID?: {
              key: string;
              canonical: { x: number; y: number; z: number };
            };
          };
        };
        const key = failureKey(detail);
        failures.add(key ?? "style:" + event.error?.message);
        const tile = detail.tile?.tileID?.canonical;
        const status = (event.error as { status?: number })?.status;
        if (
          key &&
          tile &&
          detail.sourceId &&
          !retried.has(key) &&
          (status === undefined || status === 0 || status >= 500)
        ) {
          retried.add(key);
          const sourceId = detail.sourceId;
          // Retry this failed tile once; never continuously retry broken resources.
          const timer = window.setTimeout(() => {
            tileRetryTimers.delete(timer);
            if (
              instance.current === map &&
              visibleRef.current &&
              failures.has(key) &&
              map.getSource(sourceId)
            )
              map.refreshTiles(sourceId, [tile]);
          }, 2000);
          tileRetryTimers.add(timer);
        }
        console.warn("PentaGo: erro MapLibre", {
          message: event.error?.message,
          sourceId: detail.sourceId,
          tile: detail.tile?.tileID?.key,
        });
        setResourceError(
          t("Não foi possível carregar parte do mapa. As etapas e horários continuam disponíveis em texto."),
        );
      });
      map.on("sourcedata", (event) => {
        // Metadata and tile successes have separate keys; another tile succeeding
        // must never hide an outstanding failure.
        if (!event.tile && event.sourceDataType !== "metadata") return;
        const key = failureKey(event);
        if (key && failures.delete(key) && failures.size === 0)
          setResourceError("");
      });
    } catch {
      setError(
        t("O mapa não está disponível neste navegador. Consulta as etapas em texto."),
      );
      return;
    }
    // Only react to real canvas dimension changes (rotation, viewport/keyboard,
    // desktop split). The bottom sheet changes its own height, not the canvas.
    let lastWidth = 0,
      lastHeight = 0,
      resizeFrame = 0;
    const observer = new ResizeObserver(() => {
      if (resizeFrame) return;
      resizeFrame = window.requestAnimationFrame(() => {
        resizeFrame = 0;
        const node = container.current;
        if (!visibleRef.current || !node?.clientWidth || !node.clientHeight)
          return;
        if (node.clientWidth === lastWidth && node.clientHeight === lastHeight)
          return;
        lastWidth = node.clientWidth;
        lastHeight = node.clientHeight;
        map.resize();
      });
    });
    observer.observe(container.current);
    return () => {
      observer.disconnect();
      if (resizeFrame) window.cancelAnimationFrame(resizeFrame);
      for (const timer of tileRetryTimers) window.clearTimeout(timer);
      closeVehicle.current?.();
      instance.current = null;
      map.remove();
    };
  }, [activeDataset]);
  useEffect(() => {
    const map = instance.current;
    setSatelliteError("");
    if (!mapReady || !map?.getLayer("satellite")) return;
    if (!satellite) {
      setSatelliteLoading(false);
      map.setLayoutProperty("satellite", "visibility", "none");
      return;
    }
    setSatelliteLoading(true);
    // Keep requesting visible tiles, but reveal them together over the normal map.
    map.setPaintProperty("satellite", "raster-opacity", 0.001);
    let completed = false;
    const reveal = () => {
      if (completed || instance.current !== map || !map.isSourceLoaded("satellite")) return;
      completed = true;
      window.clearTimeout(timeout);
      map.setPaintProperty("satellite", "raster-opacity", 1);
      setSatelliteLoading(false);
    };
    const unavailable = () => {
      if (completed || instance.current !== map) return;
      completed = true;
      map.setLayoutProperty("satellite", "visibility", "none");
      setSatelliteLoading(false);
      setSatelliteError("Não foi possível carregar o satélite. O mapa normal mantém-se disponível.");
    };
    const timeout = window.setTimeout(unavailable, 15000);
    // Source state can still be "loaded" immediately after a hidden layer is enabled.
    // Wait for the render cycle and its requested tiles to settle before revealing it.
    map.on("idle", reveal);
    map.setLayoutProperty("satellite", "visibility", "visible");
    return () => { window.clearTimeout(timeout); map.off("idle", reveal); };
  }, [satellite, mapReady]);
  useEffect(() => {
    if (!visible) return;
    const frame = window.requestAnimationFrame(() => {
      const node = container.current;
      if (node?.clientWidth && node.clientHeight) instance.current?.resize();
    });
    return () => window.cancelAnimationFrame(frame);
  }, [visible, activeDataset]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !activeDataset) return;
    let controller: AbortController | undefined;
    let timer: number | undefined;
    let covered: MapArea | undefined;
    let pendingArea: MapArea | undefined;
    let desiredArea: MapArea | undefined;
    let loadedStops = emptyPoints();
    let disposed = false;
    const refresh = () => {
      if (!visibleRef.current) return;
      window.clearTimeout(timer);
      if (!stopsVisible) {
        controller?.abort();
        pendingArea = undefined;
        setOverlay(map, "network-stops", emptyPoints());
        setStopStatus("");
        return;
      }
      if (map.getZoom() < 13) {
        setStopStatus(t("Aproxima o mapa para ver as paragens."));
        return;
      }
      const b = map.getBounds();
      const visible = {
        south: b.getSouth(),
        west: b.getWest(),
        north: b.getNorth(),
        east: b.getEast(),
      };
      if (
        visible.north - visible.south > 0.4 ||
        visible.east - visible.west > 0.4
      ) {
        setStopStatus(t("Aproxima o mapa para ver as paragens."));
        return;
      }
      desiredArea = visible;
      if (covered && coversArea(covered, visible)) {
        if (pendingArea && !coversArea(pendingArea, visible)) {
          controller?.abort();
          pendingArea = undefined;
        }
        setStopStatus("");
        return;
      }
      if (pendingArea && coversArea(pendingArea, visible)) return;
      controller?.abort();
      pendingArea = undefined;
      timer = window.setTimeout(async () => {
        const request = new AbortController();
        controller = request;
        const fetchArea = (area: MapArea) => {
          const q = new URLSearchParams({
            south: String(area.south),
            west: String(area.west),
            north: String(area.north),
            east: String(area.east),
          });
          return api(
            `/api/p1/mapa/${encodeURIComponent(activeDataset)}/paragens?${q}`,
            { signal: request.signal },
          );
        };
        try {
          let area = bufferedArea(visible);
          pendingArea = area;
          let response = await fetchArea(area);
          if (disposed || request.signal.aborted) return;
          // A dense buffer may hit the 500-stop limit; prefer the actual viewport then.
          if (response.limitado && !coversArea(visible, area)) {
            area = desiredArea ?? visible;
            pendingArea = area;
            response = await fetchArea(area);
          }
          if (disposed || request.signal.aborted) return;
          const data = pointData(response.paragens);
          loadedStops = response.limitado
            ? retainVisibleStops(loadedStops, data, visible)
            : data;
          setOverlay(map, "network-stops", loadedStops);
          covered = response.limitado ? undefined : area;
          setStopStatus(
            response.limitado
              ? t("Aproxima o mapa para ver mais paragens.")
              : data.features.length
                ? ""
                : t("Sem paragens nesta área."),
          );
        } catch {
          if (!disposed && !request.signal.aborted)
            setStopStatus(t("Não foi possível atualizar as paragens."));
        } finally {
          if (controller === request) pendingArea = undefined;
        }
      }, 250);
    };
    if (map.getSource("network-stops")) refresh();
    else map.once("load", refresh);
    map.on("moveend", refresh);
    return () => {
      disposed = true;
      controller?.abort();
      window.clearTimeout(timer);
      map.off("load", refresh);
      map.off("moveend", refresh);
    };
  }, [activeDataset, stopsVisible]);
  useEffect(() => {
    const map = instance.current;
    if (!map) return;
    let disposed = false;
    let timer: number | undefined;
    let frame: number | undefined;
    let controller: AbortController | undefined;
    let previous = emptyPoints();
    const clear = () => {
      if (frame !== undefined) window.cancelAnimationFrame(frame);
      previous = emptyPoints();
      setOverlay(map, "live-vehicles", previous);
      setOverlay(map, "live-detail", previous);
    };
    let expiryTimer: number | undefined;
    const render = (data: ReturnType<typeof emptyPoints>) => {
      window.clearTimeout(expiryTimer);
      previous = data;
      setOverlay(map, "live-vehicles", data);
      setOverlay(map, "live-detail", data);
      followVehicle.current?.(data);
      // GPS observations are authoritative. No straight-line animation across bends.
      if (data.features.length) {
        const next = Math.min(
          ...data.features.map(
            (f) => Number(f.properties?.timestamp) * 1000 + 90000,
          ),
        );
        expiryTimer = window.setTimeout(
          () => {
            const retained = {
              ...previous,
              features: previous.features.filter(
                (f) =>
                  Number(f.properties?.timestamp) * 1000 + 90000 > Date.now(),
              ),
            };
            render(retained);
            if (!retained.features.length)
              setLiveStatus(t("Sem posições GPS recentes."));
          },
          Math.max(1, next - Date.now() + 1),
        );
      }
    };
    clear();
    const poll = async () => {
      if (disposed) return;
      if (!visibleRef.current || document.visibilityState !== "visible") {
        timer = window.setTimeout(poll, 10000);
        return;
      }
      if (!liveVisible) {
        closeVehicle.current?.();
        clear();
        setLiveStatus("");
        return;
      }
      controller = new AbortController();
      try {
        const response = await api(
          "/api/p5/posicoes",
          { signal: controller.signal },
          8000,
        );
        if (disposed) return;
        const data =
          response.estado === "OK" &&
          (!response.versao_dados || response.versao_dados === activeDataset)
            ? pointData(
                lineFilter && Array.isArray(response.veiculos)
                  ? response.veiculos.filter(
                      (v: { id_linha?: string }) => v.id_linha === lineFilter,
                    )
                  : response.veiculos,
                true,
              )
            : emptyPoints();
        render(data);
        const sources = [
          ...new Set(
            data.features
              .map((f) => String(f.properties?.fonte ?? "").toUpperCase())
              .filter(Boolean),
          ),
        ];
        setLiveStatus(
          data.features.length
            ? t("{0} veículos com GPS{1}", data.features.length, sources.length ? ` · ${sources.join(", ")}` : "")
            : response.estado === "OK"
              ? lineFilter
                ? t("Sem veículos com GPS confirmado nesta linha.")
                : t("Sem posições GPS recentes.")
              : t("Posições em tempo real indisponíveis."),
        );
      } catch {
        if (!disposed) {
          render({
            ...previous,
            features: previous.features.filter(
              (f) =>
                Number(f.properties?.timestamp) * 1000 + 90000 > Date.now(),
            ),
          });
          setLiveStatus(
            previous.features.length
              ? t("Atualização GPS interrompida. Últimas observações válidas; expiram em 90 segundos após a observação.")
              : t("Posições em tempo real indisponíveis."),
          );
        }
      } finally {
        if (!disposed) timer = window.setTimeout(poll, 10000);
      }
    };
    if (map.getSource("live-vehicles")) void poll();
    else map.once("load", poll);
    return () => {
      disposed = true;
      controller?.abort();
      window.clearTimeout(timer);
      if (frame !== undefined) window.cancelAnimationFrame(frame);
      map.off("load", poll);
      window.clearTimeout(expiryTimer);
    };
  }, [activeDataset, liveVisible, lineFilter]);
  // Opt-in estimates only for the selected line, never a fallback for a known GPS feed.
  useEffect(() => {
    const map = instance.current;
    if (!map || !mapReady) return;
    let disposed = false,
      timer: number | undefined;
    const controller = new AbortController();
    setOverlay(map, "scheduled-vehicles", emptyPoints());
    setScheduledStatus("");
    if (!scheduledVisible || !lineFilter || !lineSource || !activeDataset)
      return;
    async function refresh() {
      try {
        if (!visibleRef.current || document.visibilityState !== "visible")
          return;
        const live = await api(
          "/api/p5/posicoes",
          { signal: controller.signal },
          8000,
        );
        if (disposed) return;
        if (live.versao_dados !== activeDataset) {
          setOverlay(map!, "scheduled-vehicles", emptyPoints());
          setScheduledStatus(
            t("Não foi possível confirmar a publicação das posições."),
          );
          return;
        }
        if (
          (live.fontes_conhecidas ?? live.fontes_cobertas ?? []).includes(
            lineSource,
          )
        ) {
          setOverlay(map!, "scheduled-vehicles", emptyPoints());
          setScheduledStatus(
            t("Esta fonte disponibiliza GPS; as posições programadas não o substituem."),
          );
          return;
        }
        const q = new URLSearchParams({
          id_linha: lineFilter!,
          versao_dados: activeDataset!,
        });
        const response = await api(
          "/api/p2/posicoes-programadas?" + q,
          { signal: controller.signal },
          8000,
        );
        if (disposed) return;
        const data =
          response.versao_dados === activeDataset
            ? scheduledPointData(response.dados?.veiculos)
            : emptyPoints();
        setOverlay(map!, "scheduled-vehicles", data);
        setScheduledStatus(
          data.features.length
            ? t("{0} posições estimadas pelo horário · não são GPS.", data.features.length)
            : t("Sem posições programadas estimáveis nesta linha."),
        );
      } catch {
        if (!disposed) {
          setOverlay(map!, "scheduled-vehicles", emptyPoints());
          setScheduledStatus(t("Não foi possível obter posições programadas."));
        }
      } finally {
        if (!disposed) timer = window.setTimeout(refresh, 10000);
      }
    }
    void refresh();
    return () => {
      disposed = true;
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [activeDataset, lineFilter, lineSource, scheduledVisible, mapReady]);
  useEffect(() => {
    const map = instance.current;
    if (!map) return;
    closeVehicle.current?.();
    setError("");
    if (!journey) {
      (map.getSource("journey") as GeoJSONSource | undefined)?.setData({
        type: "FeatureCollection",
        features: [],
      });
      return;
    }
    const markers: maplibregl.Marker[] = [];
    let pendingFit: MutationObserver | undefined;
    let fitFrame = 0;
    const draw = () => {
      const features: FeatureCollection<LineString> = {
        type: "FeatureCollection",
        features: [],
      };
      for (const stage of journey.etapas) {
        if (!stage.geometria?.points) continue;
        try {
          const coordinates = polyline
            .decode(stage.geometria.points, stage.geometria.precision)
            .map(([lat, lon]) => [lon, lat]);
          if (coordinates.length > 1)
            features.features.push({
              type: "Feature",
              properties: {
                modo: stage.modo,
                color: routeColor(
                  stage.fonte,
                  ["RAIL", "SUBURBAN", "SUBWAY", "TRAM"].includes(stage.modo)
                    ? "RAIL"
                    : stage.modo,
                  stage.cor_linha,
                ),
              },
              geometry: { type: "LineString", coordinates },
            });
        } catch {
          setError(
            t("Alguma geometria está indisponível. Consulta as etapas em texto."),
          );
        }
      }
      const existing = map.getSource("journey") as GeoJSONSource | undefined;
      if (existing) existing.setData(features);
      else {
        map.addSource("journey", { type: "geojson", data: features });
        map.addLayer({
          id: "journey-transit-halo",
          type: "line",
          source: "journey",
          filter: ["!=", ["get", "modo"], "WALK"],
          paint: {
            "line-width": 9,
            "line-color": dark ? "#d9e8ef" : "#344b55",
            "line-opacity": 0.75,
          },
        });
        map.addLayer({
          id: "journey-transit",
          type: "line",
          source: "journey",
          filter: ["!=", ["get", "modo"], "WALK"],
          paint: {
            "line-color": ["get", "color"],
            "line-width": 6,
          },
        });
        map.addLayer({
          id: "journey-walk",
          type: "line",
          source: "journey",
          filter: ["==", ["get", "modo"], "WALK"],
          paint: {
            "line-color": "#536872",
            "line-width": 4,
            "line-dasharray": [2, 2],
          },
        });
      }
      const points = features.features.flatMap((f) => f.geometry.coordinates);
      const stops = [
        journey.etapas[0]?.paragem_partida,
        ...journey.etapas.map((stage) => stage.paragem_chegada),
      ].filter(
        (stop) =>
          stop && Number.isFinite(stop.lat) && Number.isFinite(stop.lon),
      );
      stops.forEach((stop, index) => {
        const element = document.createElement("button");
        element.className = "map-stop";
        element.type = "button";
        element.textContent =
          index === 0 ? "A" : index === stops.length - 1 ? "B" : String(index);
        const name =
          stop.name === "START"
            ? t("Origem")
            : stop.name === "END"
              ? t("Destino")
              : stop.name;
        element.title = name ?? t("Local no mapa");
        element.setAttribute(
          "aria-label",
          (index === 0
            ? t("Origem: ")
            : index === stops.length - 1
              ? t("Destino: ")
              : t("Etapa: ")) + (name ?? t("Local no mapa")),
        );
        const marker = new maplibregl.Marker({ element })
          .setLngLat([stop.lon, stop.lat])
          .setPopup(
            new maplibregl.Popup({ offset: 18 }).setText(
              name ?? t("Local no mapa"),
            ),
          )
          .addTo(map);
        markers.push(marker);
        points.push([stop.lon, stop.lat]);
      });
      if (points.length) {
        const bounds = new maplibregl.LngLatBounds();
        for (const point of points) bounds.extend([point[0], point[1]]);
        // Fit after the virtual keyboard has closed, not to the temporary
        // reduced viewport. Do not refit on ordinary panel drags or panning.
        const fit = () => {
          pendingFit?.disconnect();
          fitFrame = window.requestAnimationFrame(() => {
            map.resize();
            map.fitBounds(bounds, {
              padding: routePadding(map, 65),
              maxZoom: 16,
              duration: window.matchMedia("(prefers-reduced-motion: reduce)")
                .matches
                ? 0
                : 300,
            });
          });
        };
        if (document.documentElement.dataset.mobileEditing) {
          pendingFit = new MutationObserver(() => {
            if (!document.documentElement.dataset.mobileEditing) fit();
          });
          pendingFit.observe(document.documentElement, {
            attributes: true,
            attributeFilter: ["data-mobile-editing"],
          });
        } else fit();
      }
    };
    if (map.getSource("network-stops")) draw();
    else map.once("load", draw);
    return () => {
      map.off("load", draw);
      pendingFit?.disconnect();
      if (fitFrame) window.cancelAnimationFrame(fitFrame);
      markers.forEach((marker) => marker.remove());
    };
  }, [journey, activeDataset]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !position) return;
    const element = document.createElement("div");
    element.className = "gps-marker";
    element.title = t("A minha localização (precisão aproximada {0} m)", Math.round(position.accuracy));
    const marker = new maplibregl.Marker({ element })
      .setLngLat([position.lon, position.lat])
      .addTo(map);
    if (!journey)
      map.easeTo({
        center: [position.lon, position.lat],
        zoom: 15,
        ...(mobileMapCover(map.getContainer())
          ? {
              padding: {
                top: 0,
                left: 0,
                right: 0,
                bottom: mobileMapCover(map.getContainer()),
              },
            }
          : {}),
        duration: 350,
      });
    return () => {
      marker.remove();
    };
  }, [position, activeDataset]);
  useEffect(() => {
    const map = instance.current;
    if (!map || !mapReady || !map.getSource("network-stops")) return;
    closeVehicle.current?.();
    const source = "selected-network-route",
      stopsSource = "selected-network-stops";
    const draw = () => {
      const lineData = {
        type: "FeatureCollection" as const,
        features:
          network && network.geometry.length > 1
            ? [
                {
                  type: "Feature" as const,
                  properties: {},
                  geometry: {
                    type: "LineString" as const,
                    coordinates: network.geometry,
                  },
                },
              ]
            : [],
      };
      const points = {
        type: "FeatureCollection" as const,
        features: (network?.stops ?? []).map((stop) => ({
          type: "Feature" as const,
          properties: {
            id: stop.id_paragem,
            nome: stop.nome,
            selected: stop.id_paragem === network?.selectedStopId,
          },
          geometry: {
            type: "Point" as const,
            coordinates: [stop.longitude, stop.latitude],
          },
        })),
      };
      if (!map.getSource(source)) {
        map.addSource(source, { type: "geojson", data: lineData });
        map.addLayer({
          id: "selected-network-halo",
          type: "line",
          source,
          paint: {
            "line-width": 8,
            "line-color": dark ? "#d9e8ef" : "#344b55",
            "line-opacity": 0.75,
          },
        });
        map.addLayer({
          id: source,
          type: "line",
          source,
          paint: { "line-width": 5, "line-color": "#006B83" },
        });
        map.addSource(stopsSource, { type: "geojson", data: points });
        map.addLayer({
          id: stopsSource,
          type: "circle",
          source: stopsSource,
          paint: {
            "circle-radius": ["case", ["get", "selected"], 10, 5],
            "circle-color": ["case", ["get", "selected"], "#f5b800", "#ffffff"],
            "circle-stroke-width": ["case", ["get", "selected"], 3, 2],
            "circle-stroke-color": [
              "case",
              ["get", "selected"],
              "#173946",
              "#006B83",
            ],
          },
        });
      } else {
        (map.getSource(source) as GeoJSONSource).setData(lineData);
        (map.getSource(stopsSource) as GeoJSONSource).setData(points);
      }
      map.setPaintProperty(
        source,
        "line-color",
        network?.color ?? (network?.mode === "RAIL" ? "#006B83" : "#08734C"),
      );
      const key = network?.stops.map((s) => s.id_paragem).join("|") ?? "";
      if (
        network &&
        key &&
        key !== lastNetworkFit.current &&
        visibleRef.current
      ) {
        const bounds = new maplibregl.LngLatBounds();
        for (const point of [
          ...network.geometry,
          ...network.stops.map((s) => [s.longitude, s.latitude]),
        ])
          if (point.every(Number.isFinite)) bounds.extend([point[0], point[1]]);
        if (!bounds.isEmpty()) {
          map.resize();
          map.fitBounds(bounds, {
            padding: routePadding(map, 50),
            maxZoom: 16,
            duration: window.matchMedia("(prefers-reduced-motion: reduce)")
              .matches
              ? 0
              : 300,
          });
        }
        lastNetworkFit.current = key;
      }
    };
    const select = (event: maplibregl.MapLayerMouseEvent) => {
      if (!picker.current && event.features?.[0]?.properties?.id)
        stopPicker.current?.(String(event.features[0].properties.id));
    };
    draw();
    map.on("click", stopsSource, select);
    return () => {
      map.off("click", stopsSource, select);
    };
  }, [network, mapReady, activeDataset]);
  useEffect(() => {
    const map = instance.current;
    const stop = network?.stops.find(
      (s) => s.id_paragem === network?.selectedStopId,
    );
    if (!map || !mapReady || !stop || focused) return;
    const label = document.createElement("div");
    label.className = "selected-stop-label";
    label.textContent = stop.nome;
    const marker = new maplibregl.Marker({
      element: label,
      anchor: "bottom",
      offset: [0, -13],
    })
      .setLngLat([stop.longitude, stop.latitude])
      .addTo(map);
    return () => {
      marker.remove();
    };
  }, [
    network?.selectedStopId,
    network?.stops,
    mapReady,
    activeDataset,
    !!focused,
  ]);
  return (
    <section aria-label={t("Mapa do percurso")} data-sheet={sheetPosition}>
      {mapMenu && (
        <button
          type="button"
          className="map-menu-dismiss"
          aria-label={t("Fechar menu do mapa")}
          onClick={(event) => {
            event.stopPropagation();
            setMapMenu(null);
          }}
        />
      )}
      <div
        className={"journey-map" + (focused ? " vehicle-focused" : "")}
        ref={container}
      />
      {focused && (
        <aside
          className={
            "focused-vehicle-card" +
            (vehicleDetailsOpen ? " vehicle-details-open" : "")
          }
          aria-label={t("Serviço selecionado")}
        >
          <button
            type="button"
            className="focus-close"
            aria-label={t("Fechar percurso do veículo")}
            onClick={() => closeVehicle.current?.()}
          >
            ×
          </button>
          <strong>{focused.title}</strong>
          <small>{focused.operator}</small>
          {focused.timing && (
            <span
              className={
                "vehicle-timing " +
                (/atraso/i.test(focused.timing)
                  ? "late"
                  : /Pontual|adiantado/i.test(focused.timing)
                    ? "ontime"
                    : "unknown")
              }
            >
              {focused.timing}
            </span>
          )}
          {(focused.stop || focused.gps || focused.note) && (
            <>
              <button
                type="button"
                className="vehicle-detail-toggle"
                aria-expanded={vehicleDetailsOpen}
                aria-controls="focused-vehicle-extra"
                onClick={() => setVehicleDetailsOpen((value) => !value)}
              >
                {vehicleDetailsOpen ? t("Recolher detalhes") : t("Próximas paragens")}
                <span aria-hidden="true">{vehicleDetailsOpen ? "⌃" : "⌄"}</span>
              </button>
              <div className="vehicle-extra" id="focused-vehicle-extra">
                {focused.stop && <small>{t("Paragem: ")}{focused.stop}</small>}
                {(focused.gps || focused.note) && (
                  <small>
                    {[focused.gps, focused.note].filter(Boolean).join(" · ")}
                  </small>
                )}
                <div className="vehicle-next-stops">
                  <strong>{t("Próximas paragens")}</strong>
                  {focused.nextStops?.length ? (
                    <table>
                      <thead>
                        <tr>
                          <th>{t("Paragem")}</th>
                          <th>{t("Programado")}</th>
                          <th>{t("Previsto")}</th>
                        </tr>
                      </thead>
                      <tbody>
                        {focused.nextStops.map((stop) => (
                          <tr
                            key={stop.ordem}
                            className={
                              stop.nome === focused.stop ? "current-stop" : ""
                            }
                          >
                            <td>{stop.nome}</td>
                            <td>
                              {formatServiceTime(stop.programado_segundos)}
                            </td>
                            <td>
                              {stop.estado === "SUPRIMIDA"
                                ? t("Omitida")
                                : stop.estado === "CANCELADA"
                                  ? t("Cancelada")
                                  : stop.previsao
                                    ? formatClock(stop.previsao)
                                    : "—"}
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  ) : (
                    <small>{t("Progressão do veículo não confirmada pelo operador.")}</small>
                  )}
                  <small>{t("—: previsão não comunicada.")}</small>
                </div>
              </div>
            </>
          )}
        </aside>
      )}
      {activeDataset && (
        <div
          ref={tools}
          className="map-tools"
          onPointerDownCapture={closeAttribution}
          onKeyDown={(e) => {
            if (e.key === "Escape") {
              setMapMenu(null);
            }
          }}
        >
          <div className="map-toolrail" aria-label={t("Controlos do mapa")}>
            <button
              type="button"
              className="map-tool"
              title={t("Enquadrar região")}
              aria-label={t("Enquadrar região")}
              onClick={() => {
                setMapMenu(null);
                closeVehicle.current?.();
                const map = instance.current;
                if (map)
                  map.fitBounds(regionalView, {
                    padding: overviewPadding(map.getContainer()),
                    maxZoom: 10,
                    duration: 350,
                  });
              }}
            >
              <Icon name="region" />
            </button>
            <button
              type="button"
              className="map-tool"
              title={t("Camadas e informação do mapa")}
              aria-label={
                mapWarning
                  ? t("Camadas e informação do mapa (aviso)")
                  : t("Camadas e informação do mapa")
              }
              aria-expanded={mapMenu === "layers"}
              aria-controls="map-layer-options"
              onClick={() =>
                setMapMenu((v) => (v === "layers" ? null : "layers"))
              }
            >
              <Icon name="layers" />
              {mapWarning && (
                <span className="map-warning-dot" aria-hidden="true" />
              )}
            </button>
          </div>
          <div
            className="map-tool-popover"
            id="map-layer-options"
            hidden={mapMenu !== "layers"}
          >
            <strong>{t("Camadas")}</strong>
            <label>{t("Vista do mapa")}<select value={satellite ? "satellite" : "map"} onChange={e=>setSatellite(e.target.value === "satellite")}>
                <option value="map">{t("Mapa")}</option>
                <option value="satellite">{t("Satélite")}</option>
              </select>
            </label>
            {satellite && <small>{t("Imagens DGT · OrtoSat2023. Portugal continental; não são imagens em tempo real.")}</small>}
            {satelliteLoading && <small role="status">{t("A carregar imagem de satélite…")}</small>}
            {satelliteError && <small role="status">{t(satelliteError)}</small>}
            <label>
              <input
                type="checkbox"
                checked={stopsVisible}
                disabled={!!focused}
                onChange={(e) => setStopsVisible(e.target.checked)}
              />{" "}{t("Paragens")}</label>
            <label>
              <input
                type="checkbox"
                checked={liveVisible}
                disabled={!!focused}
                onChange={(e) => setLiveVisible(e.target.checked)}
              />{" "}{t("Veículos em tempo real")}</label>
            {lineFilter && (
              <label>
                <input
                  type="checkbox"
                  checked={scheduledVisible}
                  disabled={!!focused}
                  onChange={(e) => setScheduledVisible(e.target.checked)}
                />{" "}{t("Posições programadas estimadas")}</label>
            )}
            {lineFilter && scheduledVisible && (
              <small>
                {scheduledStatus ||
                  t("A consultar estimativas para a linha selecionada…")}
              </small>
            )}
            {stopStatus && <small>{t(stopStatus)}</small>}
            <hr />
            <strong>{t("Cobertura e tempo real")}</strong>
            <small>
              {sources.length
                ? t("Fontes disponíveis: {0}.", sources.join(", "))
                : t("A consultar a cobertura da rede.")}
            </small>
            <small>{t("Nem todos os percursos e horários estão disponíveis.")}</small>
            <small>
              {liveVisible
                ? liveStatus || t("A consultar veículos em tempo real…")
                : t("Camada de veículos desativada.")}
            </small>
            {liveVisible && (
              <small>{t("Posições GPS atualizadas periodicamente.")}</small>
            )}
            {mapWarning && <small role="status">{t(mapWarning)}</small>}
          </div>
        </div>
      )}
      {mapWarning && (!mapReady || error.startsWith(t("Alguma geometria"))) && (
        <div className="map-failure" role="status">
          <p>{t(mapWarning)}</p>
        </div>
      )}
      {journey && (
        <p className="hint map-legend">{t("Linhas: cor do serviço · Tracejado: a pé")}</p>
      )}
    </section>
  );
}
