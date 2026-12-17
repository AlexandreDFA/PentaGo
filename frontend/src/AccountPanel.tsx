import { t } from "./i18n";
import { useEffect, useRef, useState } from "react";
import { api, sessionMutation, ApiError } from "./http";
export type Account = {
  id_conta: string;
  utilizador: string;
  email?: string;
  papel: string;
};
export function AccountPanel({
  onSession,
  onAuthenticated,
  visible = false,
}: {
  onSession: (account: Account | null) => void;
  onAuthenticated?: () => void;
  visible?: boolean;
}) {
  const [account, setAccount] = useState<Account | null>(null),
    [mode, setMode] = useState<"login" | "register">("login");
  const [email, setEmail] = useState(""),
    [password, setPassword] = useState(""),
    [consent, setConsent] = useState(false),
    [busy, setBusy] = useState(false),
    [message, setMessage] = useState(""),
    [messageError, setMessageError] = useState(false);
  const [erasePassword, setErasePassword] = useState(""),
    [eraseBusy, setEraseBusy] = useState(false),
    [eraseMessage, setEraseMessage] = useState(""),
    [eraseConfirmed, setEraseConfirmed] = useState(false);
  const [operation, setOperation] = useState<string | null>(null),
    [proof, setProof] = useState<string | null>(null);
  const sessionRef = useRef(onSession);
  sessionRef.current = onSession;
  const revision = useRef(0);
  const busyRef = useRef(false);
  function updateSession(user: Account | null) {
    setAccount(user);
    sessionRef.current(user);
  }
  async function current(signal?: AbortSignal) {
    const id = ++revision.current;
    let state;
    try {
      state = await api("/api/p6/sessao", { signal });
    } catch (e) {
      if (signal?.aborted || id !== revision.current) return;
      if (
        signal &&
        e instanceof ApiError &&
        ["unauthorized", "forbidden"].includes(e.kind)
      ) {
        updateSession(null);
        return;
      }
      throw e;
    }
    if (signal?.aborted || id !== revision.current) return;
    if (
      typeof state?.autenticado !== "boolean" ||
      (state.autenticado && typeof state.conta?.papel !== "string")
    )
      throw new Error(t("Não foi possível verificar a sessão."));
    const confirmed: Account | null = state.autenticado ? state.conta : null;
    updateSession(confirmed);
    return confirmed;
  }
  useEffect(() => {
    const controller = new AbortController();
    const refresh = () => {
      if (!busyRef.current)
        void current(controller.signal).catch(() => {
          /* Keep the last confirmed state on transient failures. */
        });
    };
    refresh();
    window.addEventListener("focus", refresh);
    return () => {
      controller.abort();
      window.removeEventListener("focus", refresh);
    };
  }, [visible]);
  useEffect(() => {
    if (!operation || !proof) return;
    let cancelled = false;
    const timer = window.setInterval(async () => {
      try {
        const result = await api(
          `/api/p6/conta/eliminacao/${encodeURIComponent(operation)}`,
          { headers: { "X-PentaGo-Comprovativo": proof } },
        );
        const state = result.dados?.estado;
        if (cancelled) return;
        if (state === "CONCLUIDO") {
          window.clearInterval(timer);
          setOperation(null);
          setProof(null);
          setErasePassword("");
          setEraseConfirmed(false);
          revision.current++;
          updateSession(null);
          setEraseMessage(
            t("Conta eliminada. Favoritos removidos e dados de bilhética anonimizados."),
          );
        } else if (state === "FALHA") {
          window.clearInterval(timer);
          setOperation(null);
          setProof(null);
          setEraseMessage(
            t("Não foi possível concluir a eliminação. Contacta o suporte do protótipo."),
          );
        }
      } catch (e) {
        if (!cancelled) setEraseMessage((e as Error).message);
      }
    }, 2500);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [operation, proof]);
  async function submit(e: React.FormEvent) {
    e.preventDefault();
    if (busyRef.current) return;
    const problem = !email.trim()
      ? t("Indica o email ou utilizador.")
      : mode === "register" && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim())
        ? t("Indica um email válido.")
        : !password
          ? t("Indica a palavra-passe.")
          : mode === "register" &&
              (password.length < 5 || password.length > 128)
            ? t("A palavra-passe deve ter entre 5 e 128 caracteres.")
            : mode === "register" && !consent
              ? t("Lê e aceita a informação sobre os dados do protótipo.")
              : "";
    if (problem) {
      setMessageError(true);
      setMessage(problem);
      return;
    }
    busyRef.current = true;
    revision.current++;
    setBusy(true);
    setMessageError(false);
    setMessage("");
    if (!operation) setEraseMessage("");
    try {
      if (mode === "register")
        await sessionMutation("/api/p6/registo", {
          email,
          palavra_passe: password,
          consentimento: consent,
          versao_aviso_privacidade: "1",
        });
      const csrf = await api("/p6/csrf");
      await api("/p6/login", {
        method: "POST",
        body: new URLSearchParams({
          username: email,
          password,
          _csrf: csrf.token,
        }),
      });
      setPassword("");
      const confirmed = await current();
      if (!confirmed)
        throw new Error(
          t("Não foi possível confirmar a sessão. Tenta novamente."),
        );
      setMessage(
        mode === "register"
          ? t("Conta criada e sessão iniciada.")
          : t("Sessão iniciada."),
      );
      onAuthenticated?.();
    } catch (e) {
      setMessageError(true);
      setMessage(
        e instanceof ApiError && e.kind === "unauthorized"
          ? t("Credenciais inválidas. Verifica o email e a palavra-passe.")
          : (e as Error).message,
      );
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }
  async function logout() {
    if (busyRef.current) return;
    busyRef.current = true;
    revision.current++;
    setBusy(true);
    try {
      const csrf = await api("/p6/csrf");
      await api("/p6/logout", {
        method: "POST",
        headers: { [csrf.header]: csrf.token },
      });
      updateSession(null);
      setMessageError(false);
      setMessage(t("Sessão terminada."));
    } catch (e) {
      setMessageError(true);
      setMessage((e as Error).message);
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  }
  async function erase(e: React.FormEvent) {
    e.preventDefault();
    if (busyRef.current) return;
    if (!erasePassword || !eraseConfirmed) {
      setEraseMessage(
        !erasePassword
          ? t("Confirma a tua palavra-passe.")
          : t("Confirma que pretendes eliminar a tua conta."),
      );
      return;
    }
    busyRef.current = true;
    revision.current++;
    setEraseBusy(true);
    setEraseMessage("");
    try {
      const csrf = await api("/p6/csrf");
      const result = await api("/api/p6/conta/eliminacao", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          [csrf.header]: csrf.token,
        },
        body: JSON.stringify({
          id_pedido: crypto.randomUUID(),
          confirmado: true,
          palavra_passe: erasePassword,
        }),
      });
      setOperation(result.dados.id_operacao);
      setProof(result.dados.comprovativo);
      setEraseMessage(
        t("Eliminação iniciada. A conta foi bloqueada e as sessões foram invalidadas; os dados dos outros componentes estão a ser tratados."),
      );
    } catch (e) {
      setEraseMessage(
        e instanceof ApiError && e.kind === "unauthorized"
          ? t("Sessão inválida ou expirada.")
          : (e as Error).message,
      );
    } finally {
      busyRef.current = false;
      setEraseBusy(false);
    }
  }
  return (
    <section className="account-panel" aria-label={t("Conta e autenticação")}>
      {account ? (
        <>
          <div className="profile-identity">
            <strong>{account.utilizador}</strong>
            <span>
              {account.papel === "GESTOR"
                ? t("Gestor")
                : account.papel === "ADMINISTRADOR"
                  ? t("Administrador")
                  : t("Passageiro")}
            </span>
          </div>
          <button disabled={busy || eraseBusy} onClick={() => void logout()}>{t("Terminar sessão")}</button>
          {account.papel === "PASSAGEIRO" && (
            <details className="account-erase">
              <summary>{t("Eliminar conta e dados pessoais")}</summary>
              <form noValidate onSubmit={(e) => void erase(e)}>
                <p>{t("Esta ação bloqueia a conta, invalida as sessões, remove os favoritos e anonimiza os dados de bilhética. Fica registada uma operação de eliminação com comprovativo. Não pode ser revertida.")}</p>
                <label>{t("Confirma a tua palavra-passe")}<input
                    type="password"
                    autoComplete="current-password"
                    maxLength={128}
                    required
                    value={erasePassword}
                    onChange={(e) => setErasePassword(e.target.value)}
                  />
                </label>
                <label>
                  <input
                    className="inline-check"
                    type="checkbox"
                    required
                    checked={eraseConfirmed}
                    onChange={(e) => setEraseConfirmed(e.target.checked)}
                  />{" "}{t("Confirmo a eliminação da minha conta.")}</label>
                <button disabled={eraseBusy}>
                  {eraseBusy ? t("A iniciar eliminação...") : t("Eliminar conta")}
                </button>
              </form>
            </details>
          )}
        </>
      ) : (
        <form noValidate onSubmit={(e) => void submit(e)}>
          <h2>
            {mode === "login" ? t("Iniciar sessão") : t("Criar conta de Passageiro")}
          </h2>
          <label>
            {mode === "login" ? t("Email ou utilizador") : t("Email")}
            <input
              type={mode === "register" ? "email" : "text"}
              autoComplete="username"
              maxLength={150}
              required
              value={email}
              onChange={(e) => setEmail(e.target.value)}
            />
          </label>
          <label>{t("Palavra-passe")}<input
              type="password"
              autoComplete={
                mode === "register" ? "new-password" : "current-password"
              }
              aria-describedby={
                mode === "register" ? "password-requirements" : undefined
              }
              maxLength={128}
              minLength={mode === "register" ? 5 : undefined}
              required
              value={password}
              onChange={(e) => setPassword(e.target.value)}
            />
          </label>
          {mode === "register" && (
            <>
              <p id="password-requirements" className="hint">{t("Usa entre 5 e 128 caracteres. Podes usar uma frase-passe.")}</p>
              <p>{t("Protótipo académico: o email identifica a conta e os favoritos ficam associados a esta. A bilhética e os pagamentos são simulados.")}</p>
              <label>
                <input
                  className="inline-check"
                  type="checkbox"
                  required
                  checked={consent}
                  onChange={(e) => setConsent(e.target.checked)}
                />{" "}{t("Li a informação sobre os dados deste protótipo (versão 1).")}</label>
            </>
          )}
          <button disabled={busy}>
            {busy
              ? t("A processar...")
              : mode === "login"
                ? t("Entrar")
                : t("Criar conta")}
          </button>
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              setMode(mode === "login" ? "register" : "login");
              setPassword("");
              setConsent(false);
              setMessage("");
              if (!operation) setEraseMessage("");
            }}
          >
            {mode === "login" ? t("Registar nova conta") : t("Já tenho conta")}
          </button>
        </form>
      )}
      {eraseMessage && <p role="status">{t(eraseMessage)}</p>}
      {operation && (
        <p className="hint">{t("Operação ")}{operation}{t(" em curso. Podes acompanhar o estado nesta janela.")}</p>
      )}
      {message && <p className={messageError ? "notice error" : "notice"} role={messageError ? "alert" : "status"}>{t(message)}</p>}
    </section>
  );
}
