import { lazy, Suspense } from "react";
import { createRoot } from "react-dom/client";
import "./style.css";
import { t } from "./i18n";
const PentaGoApp = lazy(() =>
  import("./PentaGoApp").then((module) => ({ default: module.PentaGoApp })),
);
createRoot(document.getElementById("root")!).render(
  <Suspense fallback={<p role="status">{t("A abrir PentaGo…")}</p>}>
    <PentaGoApp />
  </Suspense>,
);
