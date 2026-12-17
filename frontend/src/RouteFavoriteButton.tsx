import { t } from "./i18n";
import { useEffect, useRef, useState } from "react";
import { api, sessionMutation } from "./http";
import { Icon } from "./Brand";
import type { Account } from "./AccountPanel";
import type { Favorite } from "./FavoritesPanel";
export function RouteFavoriteButton({
  account,
  origin,
  destination,
  originLabel,
  destinationLabel,
  onLogin,
}: {
  account: Account | null;
  origin: string;
  destination: string;
  originLabel: string;
  destinationLabel: string;
  onLogin: () => void;
}) {
  const [saved, setSaved] = useState<string | null>(null),
    [open, setOpen] = useState(false),
    [name, setName] = useState(""),
    [busy, setBusy] = useState(false),
    [message, setMessage] = useState("");
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    setSaved(null);
    setMessage("");
    if (!account) return;
    const controller = new AbortController();
    api("/api/p4/favoritos", { signal: controller.signal })
      .then((r) => {
        if (!controller.signal.aborted)
          setSaved(
            r.dados.favoritos.find(
              (f: Favorite) =>
                f.tipo_favorito === "PERCURSO" &&
                f.origem === origin &&
                f.destino === destination,
            )?.id_favorito ?? null,
          );
      })
      .catch(() => {});
    return () => controller.abort();
  }, [account?.id_conta, origin, destination]);
  useEffect(() => {
    if (open) dialog.current?.showModal();
  }, [open]);
  async function save() {
    setBusy(true);
    setMessage("");
    try {
      const result = await sessionMutation("/api/p4/favoritos", {
        tipo_favorito: "PERCURSO",
        designacao: name,
        origem: origin,
        destino: destination,
        preferencias: {
          origem_nome: originLabel,
          destino_nome: destinationLabel,
        },
      });
      setSaved(result.dados.id_favorito);
      setOpen(false);
      setMessage(t("Percurso guardado."));
      window.dispatchEvent(new Event("pentago:favorites-changed"));
    } catch (e) {
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  async function remove() {
    setBusy(true);
    try {
      await sessionMutation("/api/p4/favoritos/" + saved, undefined, "DELETE");
      setSaved(null);
      setMessage("Favorito removido.");
      window.dispatchEvent(new Event("pentago:favorites-changed"));
    } catch (e) {
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <>
      <button
        type="button"
        className={"secondary " + (saved ? "favorite-saved" : "")}
        aria-pressed={Boolean(saved)}
        disabled={busy}
        onClick={() => {
          if (!account) {
            onLogin();
            return;
          }
          if (saved) {
            void remove();
            return;
          }
          setName(`${originLabel} → ${destinationLabel}`.slice(0, 100));
          setOpen(true);
        }}
      >
        <Icon name="heart" />
        {saved ? t("Remover dos favoritos") : t("Guardar percurso")}
      </button>
      {message && !open && <small role="status">{t(message)}</small>}
      {open && (
        <dialog
          ref={dialog}
          className="favorite-name-dialog"
          onCancel={() => setOpen(false)}
          aria-label={t("Guardar percurso")}
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void save();
            }}
          >
            <h2>{t("Guardar percurso")}</h2>
            <label>{t("Nome")}<input
                autoFocus
                required
                maxLength={100}
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </label>
            <div className="button-row">
              <button disabled={busy || !name.trim()}>{t("Guardar")}</button>
              <button
                type="button"
                className="secondary"
                disabled={busy}
                onClick={() => setOpen(false)}
              >{t("Cancelar")}</button>
            </div>
            {message && <p role="status">{t(message)}</p>}
          </form>
        </dialog>
      )}
    </>
  );
}
