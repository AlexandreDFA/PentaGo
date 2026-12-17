import { t, passengerLocale } from "./i18n";
import { useEffect, useId, useRef, useState } from "react";
import { api } from "./http";
import { Icon } from "./Brand";
import type { Place } from "./journeyTypes";
import { rankPlaces, placeContext } from "./placeSuggestions";
export type LocationValue = { value: string; label: string };
export function PlaceAutocomplete({
  label,
  value,
  onChange,
  onPick,
  picking = false,
}: {
  label: string;
  value: LocationValue;
  onChange: (value: LocationValue) => void;
  onPick?: () => void;
  picking?: boolean;
}) {
  const id = useId(),
    [items, setItems] = useState<Place[]>([]),
    [focused, setFocused] = useState(false),
    [active, setActive] = useState(-1),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const selected = useRef(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const blurTimer = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(blurTimer.current), []);
  useEffect(() => {
    if (!focused || selected.current || value.label.trim().length < 2) {
      setItems([]);
      setError("");
      return;
    }
    setItems([]);
    setError("");
    const controller = new AbortController();
    const timer = window.setTimeout(async () => {
      setBusy(true);
      setError("");
      try {
        const response = await api(
          "/api/p1/locais?texto=" + encodeURIComponent(value.label),
          { signal: controller.signal },
        );
        if (!controller.signal.aborted) {
          setItems(rankPlaces(response.locais ?? [], value.label));
          setActive(-1);
        }
      } catch {
        if (!controller.signal.aborted)
          setError(t("Não foi possível procurar locais. Tenta novamente."));
      } finally {
        if (!controller.signal.aborted) setBusy(false);
      }
    }, 300);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      setBusy(false);
    };
  }, [value.label, focused]);
  function choose(place: Place) {
    selected.current = true;
    onChange({
      value: place.type === "STOP" ? place.id : `${place.lat},${place.lon}`,
      label: placeContext(place)
        ? `${place.name} · ${placeContext(place)}`
        : place.name,
    });
    setItems([]);
    setFocused(false);
    if (window.matchMedia("(max-width: 800px)").matches)
      inputRef.current?.blur();
  }
  return (
    <div className="autocomplete" data-searching={focused}>
      <div className="autocomplete-heading">
        <label htmlFor={id}>{t(label)}</label>
        {onPick && (
          <button
            type="button"
            className={"field-map-pick" + (picking ? " active" : "")}
            aria-pressed={picking}
            aria-label={t("Escolher {0} no mapa", label.toLowerCase())}
            title={t("Escolher {0} no mapa", label.toLowerCase())}
            onClick={() => {
              inputRef.current?.blur();
              setFocused(false);
              onPick();
            }}
          >
            <Icon name="pin" />
          </button>
        )}
        {focused && (
          <button
            type="button"
            className="autocomplete-done"
            onPointerDown={(e) => e.preventDefault()}
            onClick={() => {
              setFocused(false);
              inputRef.current?.blur();
            }}
          >{t("Concluir")}</button>
        )}
      </div>
      <input
        id={id}
        ref={inputRef}
        role="combobox"
        aria-autocomplete="list"
        aria-expanded={focused && items.length > 0}
        aria-controls={
          focused && items.length > 0 ? id + "-options" : undefined
        }
        aria-activedescendant={
          focused && active >= 0 && active < items.length
            ? id + "-" + active
            : undefined
        }
        autoComplete="off"
        required
        placeholder={
          label === t("Origem") ? t("De onde vais sair?") : t("Para onde queres ir?")
        }
        value={value.label}
        onFocus={() => {
          window.clearTimeout(blurTimer.current);
          setFocused(true);
        }}
        onBlur={() => {
          window.clearTimeout(blurTimer.current);
          blurTimer.current = window.setTimeout(() => setFocused(false), 150);
        }}
        onChange={(e) => {
          selected.current = false;
          onChange({ value: e.target.value, label: e.target.value });
          setActive(-1);
        }}
        onKeyDown={(e) => {
          if (e.key === "Escape") {
            setItems([]);
            setFocused(false);
            if (window.matchMedia("(max-width: 800px)").matches)
              inputRef.current?.blur();
          }
          if (e.key === "ArrowDown" && items.length) {
            e.preventDefault();
            setActive((i) => (i + 1) % items.length);
          }
          if (e.key === "ArrowUp" && items.length) {
            e.preventDefault();
            setActive((i) => (i <= 0 ? items.length - 1 : i - 1));
          }
          if (e.key === "Enter" && active >= 0 && items[active]) {
            e.preventDefault();
            choose(items[active]);
          }
        }}
      />
      {busy && (
        <span className="field-status" role="status">{t("A procurar…")}</span>
      )}
      {error && <small role="status">{t(error)}</small>}
      {focused && items.length > 0 && (
        <ul
          className="autocomplete-options"
          id={id + "-options"}
          role="listbox"
        >
          {items.map((place, i) => (
            <li
              id={id + "-" + i}
              key={`${place.id ?? "place"}:${place.lat}:${place.lon}:${i}`}
              role="option"
              aria-selected={active === i}
            >
              <button
                type="button"
                className={active === i ? "active" : ""}
                onPointerDown={(e) => e.preventDefault()}
                onClick={() => choose(place)}
              >
                <span className="place-dot">
                  <Icon name={place.type === "STOP" ? "bus" : "pin"} />
                </span>
                <span>
                  {place.name}
                  <small>
                    {place.type === "STOP" ? t("Paragem") : t("Local")}
                    {placeContext(place)
                      ? ` · ${placeContext(place)}`
                      : items.some(
                            (other, k) =>
                              k !== i &&
                              other.name.trim().toLocaleLowerCase(passengerLocale()) ===
                                place.name.trim().toLocaleLowerCase(passengerLocale()),
                          )
                        ? ` · ${place.lat.toFixed(4)}, ${place.lon.toFixed(4)}`
                        : ""}
                  </small>
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
