import { english } from "./english.ts";
export type Language = "pt" | "en";
let language: Language = "pt";
try { if (typeof localStorage !== "undefined" && localStorage.getItem("pentago-language") === "en") language = "en"; } catch {}
const listeners = new Set<() => void>();
export const getLanguage = () => language;
export function subscribeLanguage(listener: () => void) { listeners.add(listener); return () => { listeners.delete(listener); }; }
export function setLanguage(next: Language) {
  if (next !== "pt" && next !== "en") return;
  if (next === language) return;
  language = next;
  try { localStorage.setItem("pentago-language", next); } catch {}
  listeners.forEach(listener => listener());
}
export const passengerLocale = () => language === "en" ? "en-GB" : "pt-PT";
const reverse = Object.fromEntries(Object.entries(english).map(([pt, en]) => [en, pt]));
const interpolate = (text: string, values: readonly unknown[]) => text.replace(/\{(\d+)\}/g, (original, index) => Number(index) < values.length ? String(values[Number(index)]) : original);
const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
const patterns = Object.entries(english).filter(([pt])=>/\{\d+\}/.test(pt)).flatMap(([pt,en])=>[
  {to:en,language:"en",pattern:new RegExp("^"+pt.split(/\{\d+\}/).map(escape).join("([\\s\\S]*?)")+"$")},
  {to:pt,language:"pt",pattern:new RegExp("^"+en.split(/\{\d+\}/).map(escape).join("([\\s\\S]*?)")+"$")},
]);
/** Explicit React-rendered messages only: never translate DOM nodes, API identifiers or published names. */
export function t(text: string, ...values: unknown[]): string {
  const key = text.trim();
  const messages = language === "en" ? english : reverse;
  let translated = Object.hasOwn(messages, key) ? messages[key] : undefined;
  if (!translated && values.length === 0) {
    for (const candidate of patterns) if (candidate.language === language) {
      const match = candidate.pattern.exec(key);
      if (match) { translated = interpolate(candidate.to, match.slice(1)); break; }
    }
  }
  if (!translated) translated = key;
  return text.slice(0, text.length - text.trimStart().length) + interpolate(translated, values) + text.slice(text.trimEnd().length);
}
