import { t } from "./i18n";
import { useEffect, useRef } from "react";
import { AccountPanel, type Account } from "./AccountPanel";

/** Keep the account panel mounted so session and erasure tracking survive closing. */
export function AccountDialog({
  open,
  onClose,
  onSession,
}: {
  open: boolean;
  onClose: () => void;
  onSession: (account: Account | null) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const node = dialog.current;
    if (!node) return;
    if (open && !node.open) node.showModal();
    if (!open && node.open) node.close();
  }, [open]);
  return (
    <dialog
      ref={dialog}
      className="profile-dialog"
      aria-labelledby="profile-title"
      onClose={onClose}
      onClick={(event) => {
        if (event.target !== event.currentTarget) return;
        const bounds = event.currentTarget.getBoundingClientRect();
        if (
          event.clientX < bounds.left ||
          event.clientX > bounds.right ||
          event.clientY < bounds.top ||
          event.clientY > bounds.bottom
        )
          onClose();
      }}
    >
      <header className="profile-heading">
        <h1 id="profile-title">{t("A minha conta")}</h1>
        <button
          type="button"
          className="secondary profile-close"
          aria-label={t("Fechar conta")}
          onClick={onClose}
        >
          ×
        </button>
      </header>
      <AccountPanel
        onSession={onSession}
        onAuthenticated={onClose}
        visible={open}
      />
      <details className="prototype-note">
        <summary>{t("Sobre o PentaGo")}</summary>
        <p>{t("Protótipo académico da Universidade do Minho. Pagamentos e bilhetes simulados, sem validade comercial.")}</p>
      </details>
    </dialog>
  );
}
