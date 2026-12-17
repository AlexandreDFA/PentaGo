import { t } from "./i18n.ts";
/** Human clock times, never change the underlying seconds or ISO values. */
export function formatClock(value: string | number | Date): string {
  const date = value instanceof Date ? value : new Date(value);
  if (!Number.isFinite(date.getTime())) return "—";
  return date.toLocaleTimeString("pt-PT", {hour:"2-digit",minute:"2-digit",timeZone:"Europe/Lisbon"});
}
export function formatServiceTime(value: string | number | null | undefined): string {
  let seconds: number;
  if(typeof value==="number") seconds=value;
  else if(typeof value==="string" && /^\d+:\d{2}(:\d{2})?$/.test(value)) {
    const [h,m,s=0]=value.split(":").map(Number); if(m>=60||s>=60)return "—"; seconds=h*3600+m*60+s;
  } else return "—";
  if(!Number.isFinite(seconds)||seconds<0)return "—";
  const day=Math.floor(seconds/86400),h=Math.floor(seconds/3600)%24,m=Math.floor(seconds/60)%60;
  return `${String(h).padStart(2,"0")}:${String(m).padStart(2,"0")}${day?` (+${day} ${t(day===1?"dia":"dias")})`:""}`;
}
/** Regional wall-clock input, independent of the passenger's device timezone. */
export function lisbonInput(value: Date | string = new Date()): string {
  const date = value instanceof Date ? value : new Date(value);
  const fields = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {timeZone:'Europe/Lisbon',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).formatToParts(date).map(p=>[p.type,p.value]));
  return `${fields.year}-${fields.month}-${fields.day}T${fields.hour}:${fields.minute}`;
}
export function lisbonInstant(value:string):string|null {
  if(!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(value))return null;
  const utc=Date.parse(value+'Z');if(!Number.isFinite(utc))return null;
  // mainland Portugal uses UTC / UTC+1. Repeated autumn times choose the first occurrence.
  for(const offset of [3600000,0]) {const candidate=new Date(utc-offset);if(lisbonInput(candidate)===value)return candidate.toISOString();}
  return null;
}
export function departureCutoff(time:string,nextDay=false):number {
  if(!/^\d{2}:\d{2}$/.test(time))throw new Error('Hora inválida');
  const [h,m]=time.split(':').map(Number);
  if(h>23||m>59)throw new Error('Hora inválida');
  return (nextDay?86400:0)+h*3600+m*60;
}

/** Countdown for a known absolute departure, not a GTFS service-day time. */
export function departureCountdown(value: string | null | undefined, now: number): string | undefined {
  if (!value || !/(?:Z|[+-]\d{2}:\d{2})$/i.test(value) || !Number.isFinite(now)) return undefined;
  const remaining = Date.parse(value) - now;
  if (!Number.isFinite(remaining) || remaining < 0 || remaining > 3600000) return undefined;
  return remaining === 0 ? "Agora" : `${Math.ceil(remaining / 60000)} min`;
}

/** Use the dated departure's GTFS origin, including midnight and DST transitions. */
export function tripPassageTime(seconds: number | undefined, referenceSeconds: number,
  referenceInstant: string | undefined, serviceDay: string): string {
  if (seconds == null || !Number.isFinite(seconds)) return "—";
  const reference = Date.parse(referenceInstant ?? "");
  if (!Number.isFinite(reference) || !Number.isFinite(referenceSeconds)) return formatServiceTime(seconds);
  const instant = new Date(reference + (seconds - referenceSeconds) * 1000);
  const day = lisbonInput(instant).slice(0, 10);
  return formatClock(instant) + (day !== serviceDay ? ` · ${day.split("-").reverse().join("/")}` : "");
}
