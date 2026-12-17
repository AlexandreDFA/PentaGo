import { t } from "./i18n";
import { useRef, type RefObject } from "react";
export type SheetPosition = "collapsed" | "expanded";
const positions: SheetPosition[] = ["collapsed", "expanded"];

/** The same snap heights are used by the mobile CSS and map framing. */
export function sheetHeights(available: number) {
  const max = Math.max(0, available - 8);
  const min = Math.min(104, max);
  return [min, max];
}

/** Drag only the handle; forms and lists scroll independently. */
export function MobileSheetControls({position,onChange,panel,contentId="planner-content",label="planeamento"}: {
  position: SheetPosition;
  onChange: (position: SheetPosition) => void;
  panel: RefObject<HTMLElement | null>;
  contentId?: string;
  label?: string;
}) {
  const drag = useRef<{pointer: number; y: number; height: number; moved: boolean; started: number; latest: number} | null>(null);
  const suppressClick = useRef(false);
  function finish(cancelled = false) {
    const current = drag.current;
    const host = panel.current?.parentElement;
    if (!current || !host) return;
    const anchors = sheetHeights(host.clientHeight);
    if (!cancelled && current.moved) {
      const height = current.height + current.y - current.latest;
      let closest = anchors.reduce((best,value,index) => Math.abs(value-height) < Math.abs(anchors[best]-height) ? index : best, 0);
      // A short deliberate flick can advance one snap even if it did not cross
      // the midpoint. A slow drag follows the nearest anchor instead.
      const delta = current.y - current.latest;
      const elapsed = performance.now() - current.started;
      const start = positions.indexOf(position);
      if (closest === start && Math.abs(delta) > 24 && elapsed < 300)
        closest = Math.max(0, Math.min(1, start + Math.sign(delta)));
      onChange(positions[closest]);
    }
    suppressClick.current = !cancelled && current.moved;
    drag.current = null;
    delete host.dataset.sheetDragging;
    host.style.removeProperty("--sheet-drag-height");
  }
  return <div className="mobile-sheet-controls">
    <button type="button" className="sheet-grip" aria-label={t("Ajustar painel de {0}", label)} aria-controls={contentId} aria-expanded={position !== "collapsed"}
      onPointerDown={event => {
        if (event.button !== 0 || !event.isPrimary) return;
        const node = panel.current;
        if (!node) return;
        suppressClick.current = false;
        drag.current = {pointer:event.pointerId,y:event.clientY,height:node.getBoundingClientRect().height,moved:false,started:performance.now(),latest:event.clientY};
        event.currentTarget.setPointerCapture(event.pointerId);
      }}
      onPointerMove={event => {
        const current=drag.current,host=panel.current?.parentElement;
        if (!current || !host || current.pointer !== event.pointerId) return;
        current.latest=event.clientY;
        const delta=current.y-current.latest;
        if(Math.abs(delta)>5)current.moved=true;
        if(current.moved){
          host.dataset.sheetDragging="true";
          const [min,max]=sheetHeights(host.clientHeight);
          host.style.setProperty("--sheet-drag-height",`${Math.max(min,Math.min(max,current.height+delta))}px`);
        }
      }}
      onPointerUp={event=>{if(drag.current?.pointer===event.pointerId){drag.current.latest=event.clientY;finish();}}}
      onPointerCancel={()=>finish(true)} onLostPointerCapture={()=>finish(true)}
      onClick={()=>{
        if(suppressClick.current){suppressClick.current=false;return;}
        onChange(position==="collapsed"?"expanded":"collapsed");
      }}
      onKeyDown={event=>{
        if(event.key==="ArrowUp"||event.key==="ArrowDown"){
          event.preventDefault();
          onChange(positions[Math.max(0,Math.min(1,positions.indexOf(position)+(event.key==="ArrowUp"?1:-1)))]);
        }
      }}>
      <span className="sheet-grip-line" aria-hidden="true"/>
      <span className="sr-only">{t("Arrasta ou toca para mudar a altura. Usa também as setas do teclado.")}</span>
    </button>
    <button type="button" className="sheet-step" aria-controls={contentId} aria-expanded={position!=="collapsed"} aria-label={position==="collapsed"?t("Abrir {0}", label):t("Recolher {0}", label)} onClick={()=>onChange(position==="collapsed"?"expanded":"collapsed")}>
      <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={position==="collapsed"?"m6 15 6-6 6 6":"m6 9 6 6 6-6"}/></svg>
    </button>
  </div>;
}
