import {sourceColors} from "./operatorColors.ts";
import type { FeatureCollection, Point } from "geojson";
import type { GeoJSONSource, Map as LibreMap } from "maplibre-gl";

// Overview of the city centres, not an assertion of the OSM data boundary.
export const regionalView: [[number, number], [number, number]] = [[-8.91,41.36],[-8.20,41.76]];
export const regionalPadding = {top: 64, bottom: 40, left: 36, right: 36};
export const emptyPoints = (): FeatureCollection<Point> => ({type:"FeatureCollection",features:[]});
export function pointData(rows: unknown, live = false, now = Date.now()/1000): FeatureCollection<Point> {
  const data = emptyPoints();
  if (!Array.isArray(rows)) return data;
  for (const row of rows) {
    if (!row || typeof row !== "object") continue;
    const {latitude: lat, longitude: lon} = row;
    if (typeof lat !== "number" || typeof lon !== "number" || !Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat)>90 || Math.abs(lon)>180) continue;
    if (live && (row.tipo !== "GPS_REAL" || typeof row.timestamp !== "number" || !Number.isFinite(row.timestamp) || row.timestamp<now-90 || row.timestamp>now+120)) continue;
    data.features.push({type:"Feature",geometry:{type:"Point",coordinates:[lon,lat]},properties:{nome:live?"Veículo em tempo real":String(row.nome??"Paragem"),fonte:String(row.fonte??""),timestamp:live?row.timestamp:0,velocidade_m_s:row.velocidade_m_s,direcao:row.direcao,proxima_ordem:row.proxima_ordem,imobilizado:row.imobilizado,data_servico:row.data_servico,id_paragem:live?"":String(row.id??""),id_veiculo:live?String(row.id??row.id_viagem??""):"",id_viagem:live?String(row.id_viagem??""):"",icon:live && row.modo==="BUS"?(row.fonte!=="tub" && Object.hasOwn(sourceColors,row.fonte)?`live-bus-${row.fonte}`:"live-bus"):"live-generic"}});
  }
  return data;
}
// A separate source and contract: never accepted by the GPS parser/interpolator.
export function scheduledPointData(rows: unknown): FeatureCollection<Point> {
  const data=emptyPoints();
  if(!Array.isArray(rows))return data;
  for(const row of rows){
    if(!row || row.tipo!=="POSICAO_PROGRAMADA_ESTIMADA" || typeof row.latitude!=="number" || typeof row.longitude!=="number" || !Number.isFinite(row.latitude) || !Number.isFinite(row.longitude) || Math.abs(row.latitude)>90 || Math.abs(row.longitude)>180)continue;
    data.features.push({type:"Feature",geometry:{type:"Point",coordinates:[row.longitude,row.latitude]},properties:{nome:"Posição programada estimada",destino:String(row.destino??""),fonte:String(row.fonte??""),id_viagem:String(row.id_viagem??""),icon:"scheduled-bus"}});
  }
  return data;
}
// A modest buffer avoids re-querying when panning inside an already loaded area.
export type MapArea = {south:number; west:number; north:number; east:number};
export function coversArea(outer: MapArea, inner: MapArea): boolean {
  return outer.south<=inner.south && outer.west<=inner.west && outer.north>=inner.north && outer.east>=inner.east;
}
export function bufferedArea(area: MapArea): MapArea {
  const lat = Math.max(0, Math.min((area.north-area.south)*0.35, (0.399-(area.north-area.south))/2));
  const lon = Math.max(0, Math.min((area.east-area.west)*0.35, (0.399-(area.east-area.west))/2));
  return {south:Math.max(-90,area.south-lat),west:Math.max(-180,area.west-lon),north:Math.min(90,area.north+lat),east:Math.min(180,area.east+lon)};
}
// If a dense viewport is truncated, retain known stops that are still inside it.
export function retainVisibleStops(previous: FeatureCollection<Point>, next: FeatureCollection<Point>, area: MapArea): FeatureCollection<Point> {
  const key=(f: FeatureCollection<Point>["features"][number])=>JSON.stringify([f.properties?.fonte,f.properties?.id_paragem||[f.properties?.nome,...f.geometry.coordinates]]);
  const unique=new Map(next.features.map(f=>[key(f),f]));
  for(const f of previous.features){
    const [lon,lat]=f.geometry.coordinates;
    if(lon>=area.west&&lon<=area.east&&lat>=area.south&&lat<=area.north&&!unique.has(key(f)))unique.set(key(f),f);
    if(unique.size>=1000)break;
  }
  return {...next,features:[...unique.values()]};
}
const vehicleKey = (f: FeatureCollection<Point>["features"][number]) => {
  const p=f.properties;
  return p?.fonte && p.id_veiculo ? JSON.stringify([p.fonte,p.id_veiculo]) : null;
};
// Interpolate only between known GPS observations of the same vehicle and trip.
// Large jumps, old observations and changed trip IDs are shown directly, never extrapolated.
export function interpolateVehicles(previous: FeatureCollection<Point>, next: FeatureCollection<Point>, fraction: number): FeatureCollection<Point> {
  const t = Math.max(0,Math.min(1,fraction));
  if(t===1)return next;
  const old = new Map(previous.features.flatMap(f=>{const key=vehicleKey(f);return key ? [[key,f] as const] : [];}));
  return {...next,features:next.features.map(f=>{
    const key=vehicleKey(f), before=key?old.get(key):undefined;
    if(!before || !before.properties || !f.properties || before.properties.id_viagem!==f.properties.id_viagem)return f;
    const elapsed=Number(f.properties.timestamp)-Number(before.properties.timestamp);
    if(!Number.isFinite(elapsed)||elapsed<=0||elapsed>30)return f;
    const [x0,y0]=before.geometry.coordinates, [x1,y1]=f.geometry.coordinates;
    const meters=Math.hypot((x1-x0)*111320*Math.cos((y0+y1)*Math.PI/360),(y1-y0)*111320);
    if(meters>Math.min(600,elapsed*50))return f;
    return {...f,geometry:{type:"Point",coordinates:[x0+(x1-x0)*t,y0+(y1-y0)*t]}};
  })};
}
// Keep each eligible vehicle moving for almost the full polling interval, without extrapolation.
export function animationDuration(previous: FeatureCollection<Point>, next: FeatureCollection<Point>): number {
  const old=new Map(previous.features.flatMap(f=>{const key=vehicleKey(f);return key?[[key,f] as const]:[];}));
  const mid=interpolateVehicles(previous,next,.5);
  const intervals=mid.features.flatMap((f,i)=>{
    const key=vehicleKey(f), before=key?old.get(key):undefined;
    if(!before||f.geometry.coordinates.every((v,k)=>v===next.features[i].geometry.coordinates[k]))return [];
    return [1000*(Number(f.properties?.timestamp)-Number(before.properties?.timestamp))];
  }).sort((a,b)=>a-b);
  return intervals.length?Math.max(1000,Math.min(9500,intervals[Math.floor(intervals.length/2)])):0;
}
export function setOverlay(map: LibreMap, id: string, data: FeatureCollection<Point>) {
  (map.getSource(id) as GeoJSONSource | undefined)?.setData(data);
}
// Rasterized local SVG-like pictograms. No font server, sprite URL or external requests.
export function addVehicleIcons(map: LibreMap) {
  for (const [id, fill, kind] of [
    ["live-bus", "#08734C", "bus"],
    ["live-generic", "#006B83", "generic"],
    ["live-cluster", "#006B83", "cluster"],
    ["scheduled-bus", "#667887", "scheduled"],
    ...Object.entries(sourceColors).filter(([source])=>source!=="tub").map(([source,fill])=>[`live-bus-${source}`,fill,"bus"] as const),
  ] as const) {
    const canvas = document.createElement("canvas");
    canvas.width = canvas.height = 64;
    const ctx = canvas.getContext("2d");
    if (!ctx) continue;
    ctx.scale(2,2);
    ctx.fillStyle = fill;
    ctx.strokeStyle = "#ffffff";
    ctx.lineWidth = 2;
    ctx.beginPath(); ctx.roundRect(2,2,28,28,8); ctx.fill(); if(kind==="scheduled")ctx.setLineDash([3,2]); ctx.stroke(); ctx.setLineDash([]);
    const bus = (x: number, y: number, w: number, h: number) => {
      ctx.fillStyle = "#ffffff";
      ctx.beginPath(); ctx.roundRect(x,y,w,h,2); ctx.fill();
      ctx.fillStyle = fill; ctx.fillRect(x+2,y+2,w-4,h*0.36);
      ctx.fillRect(x+2,y+h-5,2,2); ctx.fillRect(x+w-4,y+h-5,2,2);
      ctx.fillStyle = "#ffffff"; ctx.fillRect(x+1,y+h,3,2); ctx.fillRect(x+w-4,y+h,3,2);
    };
    if (kind === "bus" || kind === "scheduled") bus(8,6,16,19);
    else if (kind === "cluster") { bus(6,5,12,15); bus(14,12,12,15); }
    else {
      ctx.strokeStyle = "#ffffff"; ctx.lineWidth = 2;
      ctx.beginPath(); ctx.arc(16,16,7,0,Math.PI*2); ctx.stroke();
      ctx.beginPath(); ctx.moveTo(16,6);ctx.lineTo(16,11);ctx.moveTo(16,21);ctx.lineTo(16,26);ctx.moveTo(6,16);ctx.lineTo(11,16);ctx.moveTo(21,16);ctx.lineTo(26,16);ctx.stroke();
    }
    map.addImage(id,ctx.getImageData(0,0,64,64),{pixelRatio:2});
  }
}
