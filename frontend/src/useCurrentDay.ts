import { useEffect, useState } from "react";
import { lisbonInput } from "./timeFormat";

/** Keep public date constraints correct across midnight without changing GTFS calendars. */
export function useCurrentDay() {
  const [day, setDay] = useState(() => lisbonInput().slice(0, 10));
  useEffect(() => {
    const update = () => setDay(lisbonInput().slice(0, 10));
    const timer = window.setInterval(update, 30000);
    document.addEventListener("visibilitychange", update);
    return () => { window.clearInterval(timer); document.removeEventListener("visibilitychange", update); };
  }, []);
  return day;
}
