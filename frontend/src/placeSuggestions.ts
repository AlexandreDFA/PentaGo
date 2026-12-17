import type { Place } from "./journeyTypes";

const normalized = (s: string) => s.normalize("NFD").replace(/\p{Diacritic}/gu, "").toLocaleLowerCase("pt-PT").replace(/[^\p{L}\p{N}]+/gu, " ").trim();

/** Only use geographic context actually returned by the geocoder. */
export function placeContext(place: Place): string {
  const areas = Array.isArray(place.areas) ? place.areas.map(a => {
    if (typeof a === "string") return a;
    if (a && typeof a === "object" && "name" in a && typeof a.name === "string") return a.name;
    return "";
  }) : [];
  const values = [place.locality, place.city, place.municipality, place.street, ...areas, place.zip];
  const seen = new Set([normalized(place.name)]);
  return values.filter((x): x is string => {
    if (typeof x !== "string" || !x.trim()) return false;
    const key = normalized(x);
    if (!key || seen.has(key)) return false;
    seen.add(key);
    return true;
  }).slice(0, 3).join(", ");
}

/** Do not merge distinct GTFS stops (including boarding platforms). */
export function rankPlaces(places: Place[], query: string): Place[] {
  const words = normalized(query).split(" ").filter(w => w.length > 1 && !["de", "da", "do", "das", "dos"].includes(w));
  const score = (p: Place) => {
    const name = normalized(p.name), full = `${name} ${normalized(placeContext(p))}`;
    return words.reduce((n, w) => n + (name.includes(w) ? 3 : full.includes(w) ? 2 : 0), 0)
      + (name === normalized(query) ? 4 : 0);
  };
  const unique: Place[] = [];
  for (const p of places.filter(p => p && typeof p.name === "string" && p.name.trim() && Number.isFinite(p.lat) && Number.isFinite(p.lon)).sort((a, b) => score(b) - score(a))) {
    const duplicate = unique.some(q => {
      if (p.type === "STOP" || q.type === "STOP") return p.type === "STOP" && q.type === "STOP" && !!p.id && p.id === q.id;
      if (normalized(p.name) !== normalized(q.name) || normalized(placeContext(p)) !== normalized(placeContext(q))) return false;
      // Approximately 50 m: remove repeated geocoder hits at virtually the same place.
      const dy = (p.lat - q.lat) * 111320, dx = (p.lon - q.lon) * 111320 * Math.cos(p.lat * Math.PI / 180);
      return Math.hypot(dx, dy) <= 50;
    });
    if (!duplicate) unique.push(p);
  }
  return unique;
}
