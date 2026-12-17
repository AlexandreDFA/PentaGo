import { useEffect, useState } from "react";

/** Fit the mobile shell to browser chrome and the keyboard, without following
 * ordinary page panning or interfering with intentional accessibility zoom. */
export function useMobileViewport() {
  const [mobile, setMobile] = useState(
    () => window.matchMedia("(max-width: 800px)").matches,
  );
  useEffect(() => {
    const media = window.matchMedia("(max-width: 800px)");
    const viewport = window.visualViewport;
    const root = document.documentElement;
    let frame = 0;
    let normalHeight = 0;
    let lastWidth = 0;
    let keyboardWasOpen = false;
    let lastEditor: Element | null = null;
    let keyboardDismissed = false;
    const clear = () => {
      root.style.removeProperty("--app-height");
      root.style.removeProperty("--viewport-top");
      delete root.dataset.mobileEditing;
      normalHeight = 0;
      keyboardWasOpen = false;
      lastEditor = null;
      keyboardDismissed = false;
    };
    const update = () => {
      frame = 0;
      setMobile(media.matches);
      if (!media.matches) {
        clear();
        return;
      }
      if (viewport && Math.abs(viewport.scale - 1) > 0.01) return;
      const height = Math.floor(Math.min(window.innerHeight, viewport?.height ?? window.innerHeight));
      const active = document.activeElement;
      const editing = active instanceof HTMLTextAreaElement ||
        (active instanceof HTMLInputElement && !["checkbox", "radio", "button", "submit", "range", "file", "hidden"].includes(active.type)) ||
        (active instanceof HTMLElement && active.isContentEditable);
      // Chrome may resize the layout viewport too; remember its height before
      // editing instead of relying exclusively on innerHeight - visualViewport.
      if (lastWidth !== window.innerWidth) {
        lastWidth = window.innerWidth;
        normalHeight = height;
        keyboardWasOpen = false;
      }
      const editor = editing ? active : null;
      if (editor !== lastEditor) {
        lastEditor = editor;
        keyboardDismissed = false;
      }
      if (!normalHeight || (!editing && !keyboardWasOpen)) normalHeight = height;
      const keyboard = (editing || keyboardWasOpen) &&
        Math.max(normalHeight - height, window.innerHeight - height) > 100;
      if (keyboard) keyboardDismissed = false;
      else if (keyboardWasOpen && editing) keyboardDismissed = true;
      keyboardWasOpen = keyboard;
      if ((editing && !keyboardDismissed) || keyboard) root.dataset.mobileEditing = "true";
      else delete root.dataset.mobileEditing;
      root.style.setProperty("--app-height", `${Math.max(1, height)}px`);
      root.style.setProperty("--viewport-top", `${keyboard ? Math.max(0, Math.round(viewport?.offsetTop ?? 0)) : 0}px`);
    };
    const schedule = () => {
      if (!frame) frame = window.requestAnimationFrame(update);
    };
    update();
    media.addEventListener("change", schedule);
    window.addEventListener("resize", schedule);
    viewport?.addEventListener("resize", schedule);
    viewport?.addEventListener("scroll", schedule);
    document.addEventListener("focusin", schedule);
    document.addEventListener("focusout", schedule);
    return () => {
      if (frame) window.cancelAnimationFrame(frame);
      media.removeEventListener("change", schedule);
      window.removeEventListener("resize", schedule);
      viewport?.removeEventListener("resize", schedule);
      viewport?.removeEventListener("scroll", schedule);
      document.removeEventListener("focusin", schedule);
      document.removeEventListener("focusout", schedule);
      clear();
    };
  }, []);
  return mobile;
}
