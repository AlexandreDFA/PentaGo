async (page) => {
  // Playwright CLI run-code function. Only UI reads/searches; no production code changes.
  await page.evaluate(() => {
    if (window.__rnfMeasurement) return;
    const map = window.__rnfMap;
    if (!map?.getSource("journey")) throw Error("Select a real journey and identify the MapLibre ref before measuring");
    window.__rnfMeasurement = { records: [], active: null };
    const measure = () => {
      const state = window.__rnfMeasurement.active;
      if (!state?.responseAt) return;
      if (!state.textAt && document.querySelector(".journey-option")) state.textAt = performance.now();
      if (state.sourceAt && map.isSourceLoaded("journey") && map.queryRenderedFeatures({ layers: ["journey-transit", "journey-walk"] }).length) {
        state.mapAt ??= performance.now();
        if (map.areTilesLoaded()) state.tilesAt ??= performance.now();
      }
    };
    map.on("render", measure);
    new MutationObserver(() => requestAnimationFrame(measure)).observe(document.body, { childList: true, subtree: true });
    const source = map.getSource("journey"), setData = source.setData;
    source.setData = function(data, ...args) {
      const state = window.__rnfMeasurement.active;
      if (state && data?.features?.length) state.sourceAt = performance.now();
      return setData.call(this, data, ...args);
    };
    const fetch = window.__rnfOriginalFetch ?? window.fetch;
    window.fetch = async (...args) => {
      const response = await fetch(...args);
      if (String(args[0]).includes("/api/p1/pesquisar")) {
        const clone = response.clone(), state = window.__rnfMeasurement.active;
        clone.json().then(data => {
          if (!state) return;
          const resource = performance.getEntriesByName(new URL(String(args[0]), location.href).href).at(-1);
          state.responseAt = resource?.responseEnd || performance.now();
          state.status = response.status;
          state.alternatives = data.percursos?.length ?? 0;
          state.dataset = data.versao_dados;
          requestAnimationFrame(measure);
        });
      }
      return response;
    };
    document.addEventListener("submit", () => {
      if (window.__rnfMeasurement.active) window.__rnfMeasurement.active.clickAt = performance.now();
    }, true);
  });
  for (let i = 0; i < 10; i++) {
    const index = await page.evaluate(() => window.__rnfMeasurement.records.length);
    const edit = page.getByRole("button", { name: "Alterar pesquisa", exact: true });
    if (await edit.isVisible()) await edit.click();
    if (index && index % 5 === 0) await page.getByRole("button", { name: "Trocar origem e destino", exact: true }).click();
    const when = `2026-12-18T${String(8 + index % 5).padStart(2, "0")}:00`;
    await page.getByRole("textbox", { name: "Quando?", exact: true }).fill(when);
    await page.evaluate(({index,when}) => { window.__rnfMeasurement.active = {index,when}; }, {index,when});
    await page.getByRole("button", { name: "Encontrar viagem", exact: true }).click();
    let error;
    try { await page.waitForFunction(() => {
      const s = window.__rnfMeasurement.active;
      return s.responseAt && s.textAt && s.mapAt && s.tilesAt;
    }, undefined, {timeout: 20000}); } catch (failure) { error = failure.message; }
    await page.evaluate(error => {
      const s = window.__rnfMeasurement.active;
      window.__rnfMeasurement.records.push({...s, error,
        textMs: s.textAt - s.clickAt, mapMs: s.mapAt - s.responseAt, mapWithTilesMs: s.tilesAt - s.responseAt});
      window.__rnfMeasurement.active = null;
    }, error);
    if (error) break;
  }
  return await page.evaluate(() => ({
    scope: "Real GCP HTTPS UI, Chromium headless desktop, warm browser/map cache, no CPU/network throttling; one passenger at a time; map measured from response body availability to source-loaded rendered geometry and loaded tiles.",
    userAgent: navigator.userAgent, viewport: {width: innerWidth, height: innerHeight},
    records: window.__rnfMeasurement.records
  }));
}
