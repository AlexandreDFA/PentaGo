import { useEffect, useSyncExternalStore } from "react";
import { getLanguage, subscribeLanguage } from "./i18n";

/** Root subscription re-renders passenger components without replacing their state or touching the DOM tree. */
export function useLanguage() {
  const language = useSyncExternalStore(subscribeLanguage, getLanguage, () => "pt" as const);
  useEffect(() => {
    document.documentElement.lang = language === "en" ? "en" : "pt-PT";
    document.title = language === "en" ? "PentaGo — Mobility" : "PentaGo — Mobilidade";
  }, [language]);
  return language;
}
