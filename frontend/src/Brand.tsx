import type { ReactNode } from "react";
export type IconName = "route" | "bus" | "train" | "heart" | "ticket" | "user" | "locate" | "pin" | "swap" | "arrow" | "back" | "walk" | "info" | "clock" | "sliders" | "layers" | "region" | "plus" | "minus" | "database" | "sun" | "moon" | "panel-close" | "panel-open";
const paths: Record<IconName, ReactNode> = {
  "panel-close": <><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M9 4v16m7-12-4 4 4 4"/></>,
  "panel-open": <><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M9 4v16m4-12 4 4-4 4"/></>,
  sun: <><circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M5 5l2 2m10 10 2 2M5 19l2-2M17 7l2-2"/></>,
  moon: <path d="M20.9 13A9 9 0 0 1 11 3.1 9 9 0 1 0 20.9 13Z"/>,
  route: <><circle cx="6" cy="18" r="3"/><path d="M9 18h5a5 5 0 0 0 0-10h-2"/><path d="m14 4-4 4 4 4"/></>,
  bus: <><rect x="4" y="3" width="16" height="16" rx="4"/><path d="M4 10h16M8 19v2m8-2v2M8 15h.01M16 15h.01"/></>,
  train: <><rect x="5" y="3" width="14" height="15" rx="4"/><path d="M5 10h14m-7-7v7M8 15h.01M16 15h.01M8 18l-3 3m11-3 3 3"/></>,
  heart: <path d="M20.8 8.6c0 3.8-8.8 9.5-8.8 9.5S3.2 12.4 3.2 8.6C3.2 3.8 9 2.8 12 7c3-4.2 8.8-3.2 8.8 1.6Z"/>,
  ticket: <><path d="M3 5h18v5a2 2 0 0 0 0 4v5H3v-5a2 2 0 0 0 0-4Z"/><path d="M14 5v3m0 3v2m0 3v3"/></>,
  user: <><circle cx="12" cy="8" r="4"/><path d="M4 21v-2a8 8 0 0 1 16 0v2"/></>,
  locate: <><circle cx="12" cy="12" r="7"/><circle cx="12" cy="12" r="2"/><path d="M12 2v3m0 14v3M2 12h3m14 0h3"/></>,
  pin: <><path d="M19 10c0 5-7 11-7 11S5 15 5 10a7 7 0 1 1 14 0Z"/><circle cx="12" cy="10" r="2"/></>,
  swap: <path d="M8 20V4m-4 4 4-4 4 4m4-4v16m-4-4 4 4 4-4"/>,
  arrow: <path d="M4 12h16m-6-6 6 6-6 6"/>, back: <path d="M20 12H4m6-6-6 6 6 6"/>,
  walk: <><circle cx="13" cy="4" r="2"/><path d="m7 21 4-7 4 3 1 4M6 11l4-3 3 1 3 4h3m-8 1 2-5"/></>,
  info: <><circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8h.01"/></>,
  clock: <><circle cx="12" cy="12" r="9"/><path d="M12 7v5l4 2"/></>,
  layers: <><path d="m12 3 10 5-10 5L2 8l10-5ZM2 12l10 5 10-5M2 16l10 5 10-5"/></>,
  region: <><path d="M8 3H3v5m13-5h5v5M3 16v5h5m8 0h5v-5"/><circle cx="12" cy="12" r="3"/></>,
  database: <><ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3"/></>,
  plus: <path d="M12 5v14M5 12h14"/>, minus: <path d="M5 12h14"/>,
  sliders: <><path d="M4 6h16M4 12h16M4 18h16"/><circle cx="9" cy="6" r="2" fill="currentColor"/><circle cx="15" cy="12" r="2" fill="currentColor"/><circle cx="8" cy="18" r="2" fill="currentColor"/></>,
};
export function Icon({name}: {name: IconName}) {
  return <svg className="ui-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{paths[name]}</svg>;
}
/** Original PentaGo mark, inspired by five vertices; not the institutional logo. */
export function BrandMark() {
  return <svg className="brand-mark" viewBox="0 0 48 48" fill="none" strokeWidth="4.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="M24 5 5 19" stroke="#006B83"/><path d="m24 5 19 14" stroke="#F5B800"/><path d="m43 19-7 23" stroke="#08734C"/><path d="M36 42H12" stroke="#E30620"/><path d="M12 42 5 19" stroke="#394548"/>
  </svg>;
}
