import type { RasterSourceSpecification } from "maplibre-gl";

/** Official mainland Portugal imagery. Loaded only when the passenger chooses satellite. */
export const satelliteSource: RasterSourceSpecification = {
  type: "raster",
  tiles: ["https://ortos.dgterritorio.gov.pt/wms/ortosat2023?SERVICE=WMS&VERSION=1.1.1&REQUEST=GetMap&LAYERS=ortoSat2023-CorVerdadeira&STYLES=&FORMAT=image/png&TRANSPARENT=TRUE&SRS=EPSG:3857&BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256"],
  tileSize: 256,
  bounds: [-9.6, 36.8, -6.1, 42.2],
  minzoom: 8,
  maxzoom: 19,
  attribution: '<a href="https://www.dgterritorio.gov.pt/formularios/ortosat2023" target="_blank" rel="noopener noreferrer">DGT · OrtoSat2023</a>',
};
