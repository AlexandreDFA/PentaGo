import { validationPresentation } from "./validationPresentation";
import { useEffect, useRef, useState } from "react";
import type { Account } from "./AccountPanel";
import { canManageData } from "./accountNavigation";
import { api, mutation, ApiError } from "./http";

function calendarDate(value: unknown): string {
  const day = String(value ?? "").slice(0, 10);
  return /^\d{4}-\d{2}-\d{2}$/.test(day)
    ? day.split("-").reverse().join("/")
    : "Sem data";
}

type PublicationBatch = {
  id: string;
  state: string;
  fontes: number;
  attempt: number;
  error_message?: string;
};
type PublicationQueue = {
  id: string;
  feed_id: string;
  decision_by: string;
  decided_at: string;
};
type Operation = {
  id: string;
  feed_id: string;
  state: string;
  feed_version?: string;
  created_at: string;
  error_message?: string;
  proposal_state?: string;
  requires_reprocess?: boolean | number;
};
type PagedResult = {
  items: unknown[];
  total: number;
  inicio: number;
  limite: number;
};
type DetailState = {
  title: string;
  kind: "erros" | "diferencas" | "transformacoes" | "publicacoes";
  operationId?: string;
  inicio: number;
  limite: number;
  total?: number;
  data: unknown;
};
type ValidationSummary = {
  stage: string;
  severity: string;
  blocking: boolean | number;
  source?: string;
  codigos: number;
  ocorrencias: number;
};
type ValidationReport = {
  stage: string;
  validator_version: string;
  validation_profile: string;
  preparation_profile?: string;
  notice_count: number;
  error_count: number;
  warning_count: number;
  info_count: number;
  report_path: string;
  created_at?: string;
};
type ValidationIssue = {
  id: number;
  entity: string;
  record_key?: string;
  severity: string;
  blocking: boolean | number;
  code: string;
  description: string;
  stage: string;
  source?: string;
  file_name?: string;
  field_name?: string;
  line_number?: number;
  occurrence_count: number;
  sample_details?: string;
};
type ErrorsResult = PagedResult & {
  resumo: ValidationSummary[];
  relatorios: ValidationReport[];
  preparacao?: { kind: string; details: unknown }[];
};

function parseSamples(raw?: string): unknown[] {
  if (!raw) return [];
  try {
    const value = JSON.parse(raw);
    return Array.isArray(value) ? value : [];
  } catch {
    return [];
  }
}
type LoadPage = (
  kind: "erros" | "diferencas" | "transformacoes",
  operationId: string,
  inicio: number,
  limite?: number,
) => Promise<void>;

function Pager({
  detail,
  loading,
  loadPage,
}: {
  detail: DetailState;
  loading: boolean;
  loadPage: LoadPage;
}) {
  if (detail.total === undefined) return null;
  return (
    <p>
      Registos: {adminNumber(detail.total === 0 ? 0 : detail.inicio + 1)}–
      {adminNumber(Math.min(detail.inicio + detail.limite, detail.total))} de{" "}
      {adminNumber(detail.total)}
      {detail.operationId && (
        <>
          <button
            disabled={loading || detail.inicio === 0}
            onClick={() =>
              void loadPage(
                detail.kind as "erros" | "diferencas" | "transformacoes",
                detail.operationId!,
                Math.max(0, detail.inicio - detail.limite),
                detail.limite,
              )
            }
          >
            Anterior
          </button>
          <button
            disabled={loading || detail.inicio + detail.limite >= detail.total}
            onClick={() =>
              void loadPage(
                detail.kind as "erros" | "diferencas" | "transformacoes",
                detail.operationId!,
                detail.inicio + detail.limite,
                detail.limite,
              )
            }
          >
            Seguinte
          </button>
        </>
      )}
    </p>
  );
}

const adminLabels: Record<string, string> = {
  REQUESTED: "Em fila para aquisição",
  RECEIVED: "Recebido · a preparar/comparar",
  VALIDATING: "Em verificação",
  CONSOLIDATING: "A consolidar aprovadas",
  CANDIDATE: "A verificar publicação candidata",
  RETRY_REQUESTED: "Repetição pedida",
  LOTE_EXPIRADO: "O processamento excedeu o prazo de 30 minutos",
  REPROCESSING: "Reprocessamento do original preservado",
  PENDING: "A aguardar decisão",
  PUBLISHED: "Publicado",
  UNCHANGED: "Sem alterações",
  FAILED: "Falhou",
  BLOCKED: "Bloqueado",
  REJECTED: "Rejeitado",
  SUPERSEDED: "Substituído",
  REPROCESS_REQUIRED: "Reprocessamento necessário",
  OBSOLETE: "Obsoleto",
  BUILD_FAILED: "Falha na preparação",
  APPROVED: "Aprovado",
  BUILDING: "A preparar",
  RUNNING: "Em curso",
  COMPLETED: "Concluído",
  ACTIVE: "Ativo",
  READY: "Pronto",
  ERROR: "Erro",
  WARNING: "Aviso",
  INFO: "Informação",
  ADDED: "Adicionado",
  REMOVED: "Removido",
  MODIFIED: "Alterado",
  ORIGINAL: "Original",
  PREPARED: "Preparado",
  feed_id: "Fonte",
  created_at: "Criado em",
  state: "Estado",
  entity: "Entidade",
  record_key: "Chave do registo",
  before: "Antes",
  after: "Depois",
  old_payload: "Antes",
  new_payload: "Depois",
  error_message: "Motivo",
  dataset_id: "Conjunto de dados",
  id: "Identificador",
  ativa: "Publicação ativa",
  kind: "Tipo",
  details: "Detalhes",
};
function humanLabel(value: string) {
  return adminLabels[value] ?? value.replaceAll("_", " ");
}
function AuditValue({ value, depth = 0 }: { value: unknown; depth?: number }) {
  if (value === null || value === undefined) return <span>—</span>;
  if (typeof value === "boolean") return <span>{value ? "Sim" : "Não"}</span>;
  if (typeof value === "string") {
    if (depth < 7 && /^[\[{]/.test(value.trim())) {
      try {
        return <AuditValue value={JSON.parse(value)} depth={depth + 1} />;
      } catch {
        /* preserve original text */
      }
    }
    return <span className="audit-text">{adminLabels[value] ?? value}</span>;
  }
  if (typeof value === "number")
    return <span>{value.toLocaleString("pt-PT")}</span>;
  if (depth >= 7)
    return (
      <details>
        <summary>Dados completos</summary>
        <pre>{JSON.stringify(value, null, 2)}</pre>
      </details>
    );
  if (Array.isArray(value))
    return value.length ? (
      <div className="audit-list">
        {value.map((item, i) => (
          <details className="audit-record" key={i}>
            <summary>
              {`Registo ${i + 1}`}
              {item &&
              typeof item === "object" &&
              !Array.isArray(item) &&
              "entity" in item
                ? ` · ${String(item.entity)}`
                : ""}
            </summary>
            <AuditValue value={item} depth={depth + 1} />
          </details>
        ))}
      </div>
    ) : (
      <p>Sem registos.</p>
    );
  if (typeof value === "object")
    return (
      <dl className="audit-fields">
        {Object.entries(value).map(([k, v]) => (
          <div key={k}>
            <dt>{humanLabel(k)}</dt>
            <dd>
              <AuditValue value={v} depth={depth + 1} />
            </dd>
          </div>
        ))}
      </dl>
    );
  return <span>{String(value)}</span>;
}
function AdminStatus({ state }: { state: string }) {
  return (
    <span
      className={
        "admin-state " +
        (["FAILED", "BLOCKED", "REJECTED", "BUILD_FAILED"].includes(state)
          ? "bad"
          : ["PUBLISHED", "ACTIVE", "COMPLETED", "UNCHANGED", "READY"].includes(
                state,
              )
            ? "good"
            : "waiting")
      }
    >
      {humanLabel(state)}
    </span>
  );
}

function adminNumber(value: unknown): string {
  return Number(value ?? 0).toLocaleString("pt-PT");
}
function adminDate(value: unknown): string {
  if (!value) return "Não disponível";
  const date = new Date(String(value));
  return Number.isFinite(date.getTime())
    ? date.toLocaleString("pt-PT", {
        timeZone: "Europe/Lisbon",
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
      })
    : "Não disponível";
}
function epochDate(value: unknown): string {
  return Number(value) > 0
    ? adminDate(new Date(Number(value) * 1000).toISOString())
    : "Não disponível";
}
function rtType(type: string): string {
  return (
    (
      {
        trip_updates: "Previsões",
        vehicle_positions: "Posições GPS",
        alerts: "Avisos",
      } as Record<string, string>
    )[type] ?? type.replaceAll("_", " ")
  );
}
function rtState(state: Record<string, unknown>): string {
  return (
    (
      {
        HTTP_429: "Fornecedor a limitar pedidos · backoff ativo",
        FEED_EXPIRADO: "Snapshot expirado",
        HTTP_TIMEOUT: "Tempo de aquisição excedido",
        PROTOBUF: "Formato inválido",
        KAFKA: "Falha no envio",
        DIFFERENTIAL_NAO_SUPORTADO: "Atualização diferencial não suportada",
      } as Record<string, string>
    )[String(state.motivo)] ??
    (state.motivo
      ? String(state.motivo).replaceAll("_", " ")
      : state.estado === "OK"
        ? "Aquisição concluída"
        : state.estado === "A_AGUARDAR"
          ? "A aguardar aquisição"
          : humanLabel(String(state.estado ?? "A verificar")))
  );
}
function entityLabel(entity: string): string {
  return (
    (
      {
        stops: "Paragens",
        stop_times: "Horas de passagem",
        routes: "Linhas",
        trips: "Viagens",
        calendar: "Calendários",
        calendar_dates: "Exceções",
        shapes: "Geometrias",
        agency: "Operadores",
        fare_products: "Produtos tarifários",
        fare_leg_rules: "Regras tarifárias",
        fare_transfer_rules: "Regras de transbordo",
        areas: "Áreas tarifárias",
        stop_areas: "Paragens por área",
        networks: "Redes",
        route_networks: "Linhas por rede",
        fare_leg_join_rules: "União de segmentos",
        area_sets: "Conjuntos de áreas",
      } as Record<string, string>
    )[entity] ?? humanLabel(entity)
  );
}
function changeLabel(value: string): string {
  return (
    (
      {
        inserir: "Inserções",
        modificar: "Modificações",
        eliminar: "Remoções",
      } as Record<string, string>
    )[value] ?? humanLabel(value)
  );
}
function preparationLabel(value: string): string {
  return (
    (
      {
        FARES_V2: "Conversão para Fares v2 e áreas tarifárias",
        CURRENCY_AMOUNT_FORMAT: "Normalização exata dos montantes",
        CAOP: "Associação territorial a municípios",
        REGIONAL_RAIL: "Seleção ferroviária regional",
        CERTIFIED_REUSE: "Reutilização de dados já certificados",
        INVALID_OPTIONAL_DISTANCE_SERIES:
          "Remoção de distâncias opcionais incoerentes",
      } as Record<string, string>
    )[value] ?? humanLabel(value)
  );
}
function preparationPurpose(value: string): string {
  return (
    (
      {
        FARES_V2:
          "Reutiliza tarifas publicadas e explicita regras excluídas ou ambíguas. Não inventa preços nem garante cobertura completa.",
        CURRENCY_AMOUNT_FORMAT:
          "Ajusta apenas a representação monetária, sem arredondar ou alterar montantes.",
        CAOP: "Associa paragens aos limites oficiais; não altera coordenadas nem afirma disponibilidade de serviço.",
        CERTIFIED_REUSE: "ZIP e perfis iguais aos dados certificados, sem correções pendentes; CAOP e OSM verificados quando ativos. Reutiliza o candidato sem repetir a preparação ou inventar diferenças. A referência à versão certificada preserva a rastreabilidade das validações anteriores.",
        REGIONAL_RAIL:
          "Restringe a oferta ferroviária à região preparada; não reconstrói serviços ausentes.",
        INVALID_OPTIONAL_DISTANCE_SERIES:
          "Remove exclusivamente campos opcionais de distância inválidos. Mantém paragens, horários e geometria; os valores originais ficam auditados.",
      } as Record<string, string>
    )[value] ??
    "Transformação registada pelo pipeline. Consulta os valores e a proveniência; não constitui garantia tarifária."
  );
}
type ChangesResult = PagedResult & {
  conjunto?: Record<string, unknown>;
  resumo?: Record<string, unknown>[];
};
type Source = {
  id: string;
  name: string;
  enabled: boolean | number;
  next_due_at?: string;
  last_acquisition?: string;
  last_state?: string;
  blocked_state?: string;
  requires_reprocess?: boolean | number;
  blocked_operation?: string;
};
type HistoryRow = {
  kind: "operation" | "publication";
  date: string;
  operation?: Operation;
  publication?: Record<string, unknown>;
};

function ValidationDetails({
  detail,
  loading,
  loadPage,
}: {
  detail: DetailState;
  loading: boolean;
  loadPage: LoadPage;
}) {
  const data = detail.data as ErrorsResult;
  return (
    <>
      <h3>Comparação das validações</h3>
      <div className="table">
        <table>
          <thead>
            <tr>
              <th>Etapa</th>
              <th>Gravidade</th>
              <th>Bloqueia</th>
              <th>Ocorrências</th>
            </tr>
          </thead>
          <tbody>
            {(data.resumo ?? []).map((r, i) => (
              <tr
                key={i}
                className={Number(r.blocking) ? "blocking-validation" : ""}
              >
                <td data-label="Etapa">{humanLabel(r.stage)}</td>
                <td data-label="Gravidade">{humanLabel(r.severity)}</td>
                <td data-label="Bloqueia">
                  {Number(r.blocking) ? "Sim" : "Não"}
                </td>
                <td data-label="Ocorrências">{adminNumber(r.ocorrencias)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <Pager detail={detail} loading={loading} loadPage={loadPage} />
      {(data.items ?? [])
        .filter((item) => {
          const i = item as ValidationIssue;
          return (
            Number(i.blocking) || !validationPresentation(i.code).technical
          );
        })
        .map((item) => {
          const issue = item as ValidationIssue;
          return (
            <details
              key={issue.id}
              className={
                "audit-record " +
                (Number(issue.blocking) ? "blocking-validation" : "")
              }
            >
              <summary>
                {humanLabel(issue.stage)} · {humanLabel(issue.severity)} ·{" "}
                {adminNumber(issue.occurrence_count)} ocorrências
                {Number(issue.blocking) ? " · BLOQUEANTE" : ""}
                <br />
                {validationPresentation(issue.code).title || issue.description}
              </summary>
              <p>{entityLabel(issue.entity)}</p>
              <details>
                <summary>Código, amostras e proveniência</summary>
                <AuditValue value={issue} />
                {parseSamples(issue.sample_details).length > 0 && (
                  <AuditValue value={parseSamples(issue.sample_details)} />
                )}
              </details>
            </details>
          );
        })}
      <details>
        <summary>Avisos de apresentação e metadados desta página</summary>
        <AuditValue
          value={(data.items ?? []).filter((item) => {
            const i = item as ValidationIssue;
            return (
              !Number(i.blocking) && validationPresentation(i.code).technical
            );
          })}
        />
      </details>
      <details>
        <summary>Relatórios técnicos e perfis de validação</summary>
        <AuditValue value={data.relatorios} />
      </details>
    </>
  );
}

export function AdminPanel({
  account,
  visible,
  onLogin,
  onUnauthorized,
}: {
  account: Account | null;
  visible: boolean;
  onLogin: () => void;
  onUnauthorized: () => void;
}) {
  const authenticated = canManageData(account);
  const unauthorized = useRef(onUnauthorized);
  unauthorized.current = onUnauthorized;
  const [adminTab, setAdminTab] = useState<"current" | "history">("current");
  const [publications, setPublications] = useState<Record<string, unknown>[]>(
    [],
  );
  const [realtime, setRealtime] = useState<
    Record<string, Record<string, unknown>>
  >({});
  const [currentError, setCurrentError] = useState("");
  const [queue, setQueue] = useState<PublicationQueue[]>([]),
    [batches, setBatches] = useState<PublicationBatch[]>([]);
  const [historyOffset, setHistoryOffset] = useState(0);
  const historyRef = useRef(0);
  const catalogAt = useRef(0),
    pollDelay = useRef(10000);
  const dialog = useRef<HTMLDialogElement | null>(null);
  const [operations, setOperations] = useState<Operation[]>([]);
  const [sources, setSources] = useState<Source[]>([]);
  const [historyKind, setHistoryKind] = useState("all");
  const [historySource, setHistorySource] = useState("");
  const [historyState, setHistoryState] = useState("");
  const [detailFilters, setDetailFilters] = useState<Record<string, string>>(
    {},
  );
  const [changeSummary, setChangeSummary] = useState<Record<string, unknown>[]>(
    [],
  );
  const [preparation, setPreparation] = useState<
    { kind: string; details: unknown }[]
  >([]);
  const historyRows: HistoryRow[] = [
    ...(historyKind === "publications"
      ? []
      : operations.map((operation) => ({
          kind: "operation" as const,
          date: operation.created_at,
          operation,
        }))),
    ...(historyKind === "imports"
      ? []
      : publications
          .filter(
            (p) =>
              (!historySource ||
                String(p.feed_ids ?? "")
                  .split(",")
                  .includes(historySource)) &&
              (!historyState || historyState === "PUBLISHED"),
          )
          .map((publication) => ({
            kind: "publication" as const,
            date: String(publication.created_at),
            publication,
          }))),
  ].sort((a, b) => Date.parse(b.date) - Date.parse(a.date));
  const [selectedFeed, setSelectedFeed] = useState("tub");
  const [message, setMessage] = useState("");
  const [transientError, setTransientError] = useState("");
  const [detail, setDetail] = useState<DetailState | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmation, setConfirmation] = useState<{
    title: string;
    description: string;
    run: (reason: string) => Promise<unknown>;
  } | null>(null);
  const [reason, setReason] = useState("");
  const confirmationInput = useRef<HTMLTextAreaElement | null>(null);
  const confirmationDialog = useRef<HTMLDialogElement | null>(null);
  useEffect(() => {
    if (confirmation) {
      confirmationDialog.current?.showModal();
      confirmationInput.current?.focus();
    }
  }, [confirmation]);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const refreshInFlight = useRef(false);
  const adminSessionRevision = useRef(0);
  const detailAbort = useRef<AbortController | null>(null);
  const refreshAbort = useRef<AbortController | null>(null);
  function invalidateSession() {
    adminSessionRevision.current++;
    pollDelay.current = 0;
    detailAbort.current?.abort();
    setDetail(null);
    setConfirmation(null);
    setOperations([]);
    setPublications([]);
    setRealtime({});
    setQueue([]);
    setBatches([]);
    setSources([]);
    catalogAt.current = 0;
    unauthorized.current();
  }

  async function refresh() {
    if (!authenticated || !visible || refreshInFlight.current) return;
    refreshInFlight.current = true;
    const controller = new AbortController();
    refreshAbort.current = controller;
    const revision = adminSessionRevision.current;
    try {
      const [ops, waiting, publications] = await Promise.all([
        api(
          "/api/admin/importacoes?" +
            new URLSearchParams({
              inicio: String(historyRef.current),
              limite: "25",
              fonte: historySource,
              estado: historyState,
            }),
          { signal: controller.signal },
        ),
        api("/api/admin/publicacoes/fila", { signal: controller.signal }),
        api("/api/admin/publicacoes/lotes", { signal: controller.signal }),
      ]);
      if (revision !== adminSessionRevision.current) return;
      setOperations(ops);
      setQueue(waiting);
      setBatches(publications);
      const active = (ops as Operation[]).some(
        (o) =>
          ![
            "PENDING",
            "PUBLISHED",
            "UNCHANGED",
            "FAILED",
            "BLOCKED",
            "REJECTED",
            "SUPERSEDED",
            "REPROCESS_REQUIRED",
            "OBSOLETE",
            "BUILD_FAILED",
          ].includes(o.state),
      );
      pollDelay.current = active || waiting.length > 0 ? 5000 : 10000;
      if (Date.now() - catalogAt.current > 10000) {
        const catalog = await api("/api/admin/fontes", {
          signal: controller.signal,
        });
        if (revision !== adminSessionRevision.current) return;
        setSources([
          ...new Map(
            (
              catalog as {
                id: string;
                name: string;
                enabled: boolean | number;
              }[]
            ).map((source) => [source.id, source]),
          ).values(),
        ]);
        catalogAt.current = Date.now();
      }
      try {
        const [published, rt] = await Promise.all([
          api("/api/admin/publicacoes", { signal: controller.signal }),
          api("/api/admin/realtime", { signal: controller.signal }),
        ]);
        if (revision !== adminSessionRevision.current) return;
        setPublications(published);
        setRealtime(rt);
        setCurrentError("");
      } catch (error) {
        if (controller.signal.aborted) return;
        if (error instanceof ApiError && error.kind === "unauthorized")
          throw error;
        setCurrentError(
          error instanceof ApiError && error.kind === "forbidden"
            ? "Esta operação não está autorizada para o teu perfil. A sessão foi preservada."
            : (error as Error).message,
        );
      }
      setTransientError("");
    } catch (e) {
      if (revision !== adminSessionRevision.current) return;
      if (e instanceof ApiError) {
        if (e.kind === "unauthorized") {
          invalidateSession();
          pollDelay.current = 0;
          setTransientError("");
        } else if (
          e.kind === "unavailable" ||
          e.kind === "timeout" ||
          e.kind === "network"
        ) {
          setTransientError(e.message);
        } else {
          setMessage(e.message);
        }
      }
    } finally {
      if (refreshAbort.current === controller) {
        refreshInFlight.current = false;
        refreshAbort.current = null;
      }
    }
  }

  useEffect(() => {
    if (!authenticated) {
      setOperations([]);
      setPublications([]);
      setRealtime({});
      setQueue([]);
      setBatches([]);
      setSources([]);
      catalogAt.current = 0;
    }
    if (!visible || !authenticated) {
      setDetail(null);
      setConfirmation(null);
      return;
    }
    pollDelay.current = 10000;
    let cancelled = false;
    let running = false;
    let timer: number | undefined;
    async function loop() {
      if (running || cancelled) return;
      running = true;
      if (document.visibilityState === "visible") await refresh();
      running = false;
      if (!cancelled && pollDelay.current > 0)
        timer = window.setTimeout(() => void loop(), pollDelay.current);
    }
    const onVisibilityChange = () => {
      if (document.visibilityState === "visible" && pollDelay.current > 0) {
        if (timer !== undefined) window.clearTimeout(timer);
        void loop();
      }
    };
    document.addEventListener("visibilitychange", onVisibilityChange);
    void loop();
    return () => {
      document.removeEventListener("visibilitychange", onVisibilityChange);
      cancelled = true;
      if (timer !== undefined) window.clearTimeout(timer);
      adminSessionRevision.current++;
      refreshAbort.current?.abort();
      refreshAbort.current = null;
      refreshInFlight.current = false;
      detailAbort.current?.abort();
    };
  }, [authenticated, visible, account?.id_conta, historySource, historyState]);

  useEffect(() => {
    if (detail && !dialog.current?.open) dialog.current?.showModal();
  }, [detail]);

  async function action(run: () => Promise<unknown>) {
    if (busy) return;
    setBusy(true);
    setMessage("");
    try {
      await run();
      catalogAt.current = 0;
      await refresh();
    } catch (e) {
      if (e instanceof DOMException && e.name === "AbortError") return;
      if (e instanceof ApiError && e.kind === "unauthorized")
        invalidateSession();
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function loadPage(
    kind: "erros" | "diferencas" | "transformacoes",
    operationId: string,
    inicio: number,
    limite = 50,
    filters = detailFilters,
  ) {
    detailAbort.current?.abort();
    const ctrl = new AbortController();
    detailAbort.current = ctrl;
    setLoadingDetail(true);
    setMessage("");
    try {
      const res = (await api(
        `/api/admin/importacoes/${operationId}/${kind}?` +
          new URLSearchParams({
            inicio: String(inicio),
            limite: String(limite),
            ...filters,
          }),
        { signal: ctrl.signal },
      )) as PagedResult;
      if (ctrl.signal.aborted) return;
      if (kind === "diferencas" && inicio === 0)
        setChangeSummary((res as ChangesResult).resumo ?? []);
      if (kind === "erros")
        setPreparation((res as ErrorsResult).preparacao ?? []);
      setDetail({
        title:
          kind === "erros"
            ? "Erros e avisos"
            : kind === "transformacoes"
              ? "Transformações auditadas"
              : "Diferenças",
        kind,
        operationId,
        inicio: res.inicio,
        limite: res.limite,
        total: res.total,
        data: res,
      });
    } catch (e) {
      if (e instanceof DOMException && e.name === "AbortError") return;
      if (e instanceof ApiError && e.kind === "unauthorized")
        invalidateSession();
      setMessage((e as Error).message);
    } finally {
      if (detailAbort.current === ctrl) setLoadingDetail(false);
    }
  }

  async function openOperation(id: string) {
    setDetailFilters({});
    setChangeSummary([]);
    setPreparation([]);
    await loadPage("erros", id, 0, 50, {});
  }
  function changeDetailFilter(key: string, value: string) {
    const filters = { ...detailFilters, [key]: value };
    setDetailFilters(filters);
    if (detail?.operationId)
      void loadPage(
        detail.kind as "erros" | "diferencas" | "transformacoes",
        detail.operationId,
        0,
        50,
        filters,
      );
  }

  function reprocess(id: string) {
    setReason("");
    setConfirmation({
      title: "Reprocessar com o perfil atual",
      description:
        "Será criada uma nova operação a partir do original preservado, com verificação do checksum e registo da origem e justificação. Os filtros e validações serão executados novamente. Não aprova nem publica dados.",
      run: (reason) =>
        mutation("/api/admin/importacoes/" + id + "/reprocessar", {
          justificacao: reason,
        }),
    });
  }
  function decide(id: string, approve: boolean) {
    setReason("");
    setConfirmation({
      title: approve ? "Aprovar proposta" : "Rejeitar proposta",
      description: approve
        ? "Esta decisão autoriza a inclusão dos dados no próximo lote consolidado. Revê os erros, diferenças e transformações antes de confirmar."
        : "A proposta será rejeitada. Os originais e o histórico são preservados.",
      run: (reason) =>
        mutation("/api/admin/importacoes/" + id + "/decisao", {
          aprovar: approve,
          justificacao: reason,
        }),
    });
  }
  function publishNow(id?: string) {
    setReason("");
    setConfirmation({
      title: id ? "Repetir publicação" : "Publicar propostas aprovadas",
      description:
        "O lote só substitui a publicação ativa depois da construção e verificação funcional do motor. A publicação válida mantém-se disponível durante a preparação.",
      run: (reason) =>
        mutation(
          id
            ? "/api/admin/publicacoes/lotes/" + id + "/repetir"
            : "/api/admin/publicacoes/consolidar",
          { justificacao: reason },
        ),
    });
  }
  async function history(offset: number) {
    historyRef.current = offset;
    setHistoryOffset(offset);
    await refresh();
  }
  return (
    <section className="admin-panel">
      <div className="admin-main">
        <header className="admin-header">
          <div>
            <p className="eyebrow">Área do Gestor</p>
            <h1>{authenticated ? "Gestão de mobilidade" : "Área reservada"}</h1>
            {authenticated && <p>Importações, propostas e publicações.</p>}
          </div>
          <span className="status-badge">
            {authenticated ? "Sessão autenticada" : "Acesso reservado"}
          </span>
        </header>
        {transientError && (
          <p role="status" aria-live="polite">
            {transientError}
          </p>
        )}
        {message && (
          <p role="status" aria-live="polite">
            {message}
          </p>
        )}
        {!authenticated ? (
          <div className="empty-state">
            <h2>Acesso reservado</h2>
            <p>
              Esta área está disponível apenas para gestores e administradores
              autorizados.
            </p>
            <button onClick={onLogin}>
              {account ? "Abrir conta" : "Iniciar sessão"}
            </button>
          </div>
        ) : (
          <>
            <nav className="admin-data-tabs" aria-label="Áreas de dados">
              <button
                className={adminTab === "current" ? "active" : "secondary"}
                aria-pressed={adminTab === "current"}
                onClick={() => setAdminTab("current")}
              >
                Visão geral
              </button>
              <button
                className={adminTab === "history" ? "active" : "secondary"}
                aria-pressed={adminTab === "history"}
                onClick={() => setAdminTab("history")}
              >
                Histórico
              </button>
              <button
                className="text-button"
                disabled={busy}
                onClick={() => {
                  catalogAt.current = 0;
                  void refresh();
                }}
              >
                Atualizar
              </button>
            </nav>
            {adminTab === "current" ? (
              <section className="admin-current">
                {publications
                  .filter((p) => p.ativa === true || p.ativa === 1)
                  .map((p) => (
                    <article
                      className="admin-current-publication"
                      key={String(p.id)}
                    >
                      <p className="eyebrow">Disponível aos passageiros</p>
                      <h2>Versão ativa · {String(p.id)}</h2>
                      <p>Publicada em {adminDate(p.created_at)}</p>
                      <details>
                        <summary>Identificadores técnicos</summary>
                        <AuditValue
                          value={{
                            dataset_id: p.dataset_id,
                            build_id: p.build_id,
                          }}
                        />
                      </details>
                    </article>
                  ))}
                <h2>Fontes e aquisições</h2>
                <div className="table">
                  <table>
                    <thead>
                      <tr>
                        <th>Fonte / estado</th>
                        <th>Aquisição</th>
                        <th>Calendários publicados</th>
                        <th>Tarifas</th>
                        <th>Ações</th>
                      </tr>
                    </thead>
                    <tbody>
                      {sources.map((source) => {
                        const published = publications.find(
                          (p) => p.ativa === true || p.ativa === 1,
                        )?.fontes;
                        const feed = (
                          Array.isArray(published) ? published : []
                        ).find((f) => f.feed_id === source.id);
                        return (
                          <tr
                            key={source.id}
                            className={
                              source.blocked_state === "PENDING"
                                ? "pending-source"
                                : ""
                            }
                          >
                            <td data-label="Fonte / estado">
                              <strong>{source.name}</strong>
                              <small>
                                {!source.enabled
                                  ? "Desativada"
                                  : source.blocked_state === "PENDING"
                                    ? "Decisão pendente · bloqueia novas aquisições"
                                    : source.blocked_state
                                      ? humanLabel(source.blocked_state)
                                      : humanLabel(
                                          source.last_state ?? "A aguardar primeira aquisição",
                                        )}
                              </small>
                            </td>
                            <td data-label="Aquisição">
                              <small>
                                Último pedido:{" "}
                                {adminDate(source.last_acquisition)}
                              </small>
                              <small>
                                {source.blocked_state === "PENDING"
                                  ? "Nova aquisição após decisão e publicação da proposta"
                                  : source.blocked_state
                                    ? "Nova aquisição após conclusão da publicação pendente"
                                    : `Próximo pedido: ${adminDate(source.next_due_at)}`}
                              </small>
                            </td>
                            <td data-label="Calendários publicados">
                              {feed
                                ? `${calendarDate(feed.inicio_calendario)} → ${calendarDate(feed.fim_calendario)}`
                                : "Não publicada"}
                            </td>
                            <td data-label="Tarifas">
                              {feed
                                ? `${adminNumber(feed.produtos_tarifarios)} produtos`
                                : "—"}
                              <small>
                                Cobertura e preços sujeitos às regras da viagem.
                              </small>
                            </td>
                            <td data-label="Ações">
                              {source.blocked_operation && (
                                <button
                                  className="secondary"
                                  onClick={() =>
                                    void openOperation(
                                      source.blocked_operation!,
                                    )
                                  }
                                >
                                  Detalhes
                                </button>
                              )}
                              {source.blocked_state === "PENDING" && (
                                <>
                                  {source.requires_reprocess && (
                                    <>
                                      <small>
                                        Perfil anterior · reprocessamento
                                        necessário
                                      </small>
                                      <button
                                        disabled={busy}
                                        onClick={() =>
                                          reprocess(source.blocked_operation!)
                                        }
                                      >
                                        Reprocessar
                                      </button>
                                    </>
                                  )}
                                  <button
                                    disabled={
                                      busy || Boolean(source.requires_reprocess)
                                    }
                                    onClick={() =>
                                      decide(source.blocked_operation!, true)
                                    }
                                  >
                                    Aprovar
                                  </button>
                                  <button
                                    className="secondary"
                                    disabled={busy}
                                    onClick={() =>
                                      decide(source.blocked_operation!, false)
                                    }
                                  >
                                    Rejeitar
                                  </button>
                                </>
                              )}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
                <details>
                  <summary>Aquisição manual</summary>
                  <div className="admin-filters">
                    <label>
                      Fonte
                      <select
                        value={selectedFeed}
                        onChange={(e) => setSelectedFeed(e.target.value)}
                      >
                        {sources
                          .filter((s) => s.enabled)
                          .map((s) => (
                            <option key={s.id} value={s.id}>
                              {s.name}
                            </option>
                          ))}
                      </select>
                    </label>
                    <button
                      disabled={
                        busy ||
                        Boolean(
                          sources.find((s) => s.id === selectedFeed)
                            ?.blocked_state,
                        )
                      }
                      onClick={() =>
                        void action(() =>
                          mutation(
                            "/api/admin/importacoes/" +
                              encodeURIComponent(selectedFeed),
                          ),
                        )
                      }
                    >
                      Obter dados
                    </button>
                  </div>
                </details>
                {queue.length > 0 && (
                  <section className="admin-publication-queue">
                    <h2>Prontas para publicação</h2>
                    <p>
                      {queue.map((q) => q.feed_id.toUpperCase()).join(", ")}
                    </p>
                    <button disabled={busy} onClick={() => publishNow()}>
                      Publicar aprovadas agora
                    </button>
                    <small>
                      A publicação válida mantém-se disponível durante a
                      preparação.
                    </small>
                  </section>
                )}
                <h2>Tempo real</h2>
                <p className="hint">
                  O intervalo externo é indicado em cada feed abaixo; consulta interna a
                  cada 10 s; GPS válido durante 90 s após a observação. Ausência
                  de previsões não significa pontualidade.
                </p>
                {currentError && (
                  <p role="status" className="notice error">
                    {currentError}
                  </p>
                )}
                <div className="realtime-status-grid">
                  {Object.entries(realtime).map(([key, state]) => (
                    <article key={key}>
                      <h3>
                        {sources.find((s) => s.id === key.split(":")[0])
                          ?.name ?? key.split(":")[0].toUpperCase()}{" "}
                        · {rtType(key.split(":")[1])}
                      </h3>
                      <strong>{rtState(state)}</strong>
                      <p>
                        Último snapshot válido:{" "}
                        {epochDate(state.ultimo_snapshot_valido)}
                      </p>
                      <p>
                        {state.idade_segundos != null
                          ? `${adminNumber(state.idade_segundos)} s · ${state.expirado ? "expirado" : "dentro da validade"}`
                          : "Sem snapshot válido"}
                      </p>
                      <small>
                        Próxima tentativa: {epochDate(state.proxima_tentativa)}
                      </small>
                      <details>
                        <summary>Diagnóstico técnico</summary>
                        <AuditValue value={state} />
                      </details>
                    </article>
                  ))}
                </div>
                {!Object.keys(realtime).length && (
                  <p>
                    Não existem feeds RT configurados ou o estado ainda não está
                    disponível.
                  </p>
                )}
              </section>
            ) : (
              <section aria-label="Histórico de dados">
                <div className="admin-filters">
                  <label>
                    Tipo
                    <select
                      value={historyKind}
                      onChange={(e) => setHistoryKind(e.target.value)}
                    >
                      <option value="all">Todos</option>
                      <option value="imports">Importações e propostas</option>
                      <option value="publications">Publicações</option>
                    </select>
                  </label>
                  <label>
                    Fonte
                    <select
                      value={historySource}
                      onChange={(e) => {
                        setHistorySource(e.target.value);
                        historyRef.current = 0;
                        setHistoryOffset(0);
                      }}
                    >
                      <option value="">Todas</option>
                      {sources.map((s) => (
                        <option key={s.id} value={s.id}>
                          {s.name}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Estado
                    <select
                      value={historyState}
                      onChange={(e) => {
                        setHistoryState(e.target.value);
                        historyRef.current = 0;
                        setHistoryOffset(0);
                      }}
                    >
                      <option value="">Todos</option>
                      {[
                        "PENDING",
                        "PUBLISHED",
                        "UNCHANGED",
                        "FAILED",
                        "BLOCKED",
                        "REJECTED",
                        "APPROVED",
                        "BUILDING",
                        "BUILD_FAILED",
                        "SUPERSEDED",
                      ].map((s) => (
                        <option key={s} value={s}>
                          {humanLabel(s)}
                        </option>
                      ))}
                    </select>
                  </label>
                </div>
                <div className="table">
                  <table>
                    <thead>
                      <tr>
                        <th>Tipo / fonte</th>
                        <th>Data</th>
                        <th>Estado</th>
                        <th>Ações</th>
                      </tr>
                    </thead>
                    <tbody>
                      {historyRows.map((row) =>
                        row.kind === "operation" ? (
                          <tr key={"op-" + row.operation!.id}>
                            <td data-label="Tipo / fonte">
                              <strong>
                                {sources.find(
                                  (s) => s.id === row.operation!.feed_id,
                                )?.name ?? row.operation!.feed_id}
                              </strong>
                              <small>
                                Importação
                                {row.operation!.proposal_state
                                  ? " · proposta"
                                  : ""}
                              </small>
                            </td>
                            <td data-label="Data">{adminDate(row.date)}</td>
                            <td data-label="Estado">
                              <AdminStatus state={row.operation!.state} />
                              {row.operation!.error_message && (
                                <small>{humanLabel(row.operation!.error_message!)}</small>
                              )}
                            </td>
                            <td data-label="Ações">
                              <button
                                disabled={loadingDetail}
                                onClick={() =>
                                  void openOperation(row.operation!.id)
                                }
                              >
                                Detalhes
                              </button>
                              {["FAILED", "REPROCESS_REQUIRED", "OBSOLETE"].includes(row.operation!.state) && row.operation!.feed_version && (
                                <button disabled={busy} onClick={() => reprocess(row.operation!.id)}>
                                  Repetir com original preservado
                                </button>
                              )}
                              {row.operation!.state === "PENDING" && (
                                <>
                                  {row.operation!.requires_reprocess && (
                                    <>
                                      <small>
                                        Perfil anterior · reprocessamento
                                        necessário
                                      </small>
                                      <button
                                        disabled={busy}
                                        onClick={() =>
                                          reprocess(row.operation!.id)
                                        }
                                      >
                                        Reprocessar
                                      </button>
                                    </>
                                  )}
                                  <button
                                    disabled={
                                      busy ||
                                      Boolean(row.operation!.requires_reprocess)
                                    }
                                    onClick={() =>
                                      decide(row.operation!.id, true)
                                    }
                                  >
                                    Aprovar
                                  </button>
                                  <button
                                    className="secondary"
                                    disabled={busy}
                                    onClick={() =>
                                      decide(row.operation!.id, false)
                                    }
                                  >
                                    Rejeitar
                                  </button>
                                </>
                              )}
                            </td>
                          </tr>
                        ) : (
                          <tr key={"pub-" + String(row.publication!.id)}>
                            <td data-label="Tipo / fonte">
                              <strong>
                                Publicação {String(row.publication!.id)}
                              </strong>
                              <small>
                                {String(
                                  row.publication!.feed_ids ?? "Consolidada",
                                )}
                              </small>
                            </td>
                            <td data-label="Data">{adminDate(row.date)}</td>
                            <td data-label="Estado">
                              <AdminStatus
                                state={
                                  row.publication!.ativa
                                    ? "ACTIVE"
                                    : "PUBLISHED"
                                }
                              />
                            </td>
                            <td data-label="Ações">
                              <button
                                onClick={() =>
                                  setDetail({
                                    title:
                                      "Publicação " +
                                      String(row.publication!.id),
                                    kind: "publicacoes",
                                    inicio: 0,
                                    limite: 1,
                                    data: row.publication,
                                  })
                                }
                              >
                                Detalhes
                              </button>
                            </td>
                          </tr>
                        ),
                      )}
                    </tbody>
                  </table>
                </div>
                {!historyRows.length && <p>Sem registos para estes filtros.</p>}
                {historyKind !== "publications" && (
                  <nav aria-label="Paginação das importações">
                    <button
                      disabled={historyOffset === 0}
                      onClick={() =>
                        void history(Math.max(0, historyOffset - 25))
                      }
                    >
                      Anteriores
                    </button>
                    <span>
                      Importações {adminNumber(historyOffset + 1)}–
                      {adminNumber(historyOffset + operations.length)}
                    </span>
                    <button
                      disabled={operations.length < 25}
                      onClick={() => void history(historyOffset + 25)}
                    >
                      Seguintes
                    </button>
                  </nav>
                )}
                <small>
                  Importações paginadas no servidor; até 100 publicações
                  recentes, ordenadas conjuntamente por data.
                </small>
                {batches.length > 0 && (
                  <details>
                    <summary>Construções e lotes de publicação</summary>
                    {batches.map((b) => (
                      <article className="audit-record" key={b.id}>
                        <AdminStatus state={b.state} />
                        <span>
                          {" "}
                          · {adminNumber(b.fontes)} fontes · tentativa{" "}
                          {adminNumber(b.attempt)}
                        </span>
                        {b.error_message && <p>{b.error_message}</p>}
                        {b.state === "FAILED" && (
                          <button
                            disabled={busy}
                            onClick={() => publishNow(b.id)}
                          >
                            Repetir publicação
                          </button>
                        )}
                        <details>
                          <summary>Identificação técnica</summary>
                          <AuditValue value={b} />
                        </details>
                      </article>
                    ))}
                  </details>
                )}
              </section>
            )}
            {detail && (
              <dialog
                ref={dialog}
                className="operation-dialog"
                onCancel={() => {
                  detailAbort.current?.abort();
                  setDetail(null);
                }}
                aria-label="Detalhes da operação"
              >
                <header className="operation-dialog-header">
                  <h2>{detail.title}</h2>
                  <button
                    className="secondary"
                    onClick={() => {
                      detailAbort.current?.abort();
                      setDetail(null);
                    }}
                  >
                    Fechar detalhes
                  </button>
                </header>
                <div className="operation-dialog-body">
                  {detail.operationId && (
                    <>
                      <nav
                        className="admin-data-tabs"
                        aria-label="Conteúdo dos detalhes"
                      >
                        {(
                          ["erros", "diferencas", "transformacoes"] as const
                        ).map((kind) => (
                          <button
                            key={kind}
                            aria-pressed={detail.kind === kind}
                            className={
                              detail.kind === kind ? "active" : "secondary"
                            }
                            disabled={loadingDetail}
                            onClick={() => {
                              setDetailFilters({});
                              void loadPage(
                                kind,
                                detail.operationId!,
                                0,
                                50,
                                {},
                              );
                            }}
                          >
                            {kind === "erros"
                              ? "Validações"
                              : kind === "diferencas"
                                ? "Diferenças"
                                : "Preparação"}
                          </button>
                        ))}
                      </nav>
                      <div className="admin-filters">
                        {detail.kind === "erros" ? (
                          <label>
                            Etapa
                            <select
                              value={detailFilters.etapa ?? ""}
                              onChange={(e) =>
                                changeDetailFilter("etapa", e.target.value)
                              }
                            >
                              <option value="">Original e preparada</option>
                              <option value="ORIGINAL">Original</option>
                              <option value="PREPARED">Preparada</option>
                              <option value="MOTIS_EXT">MOTIS</option>
                            </select>
                          </label>
                        ) : detail.kind === "diferencas" ? (
                          <>
                            <label>
                              Entidade
                              <select
                                value={detailFilters.entidade ?? ""}
                                onChange={(e) =>
                                  changeDetailFilter("entidade", e.target.value)
                                }
                              >
                                <option value="">Todas</option>
                                {[
                                  ...new Set(
                                    changeSummary.map((r) => String(r.entity)),
                                  ),
                                ].map((e) => (
                                  <option key={e} value={e}>
                                    {entityLabel(e)}
                                  </option>
                                ))}
                              </select>
                            </label>
                            <label>
                              Alteração
                              <select
                                value={detailFilters.alteracao ?? ""}
                                onChange={(e) =>
                                  changeDetailFilter(
                                    "alteracao",
                                    e.target.value,
                                  )
                                }
                              >
                                <option value="">Todas</option>
                                {["inserir", "modificar", "eliminar"].map(
                                  (t) => (
                                    <option key={t} value={t}>
                                      {changeLabel(t)}
                                    </option>
                                  ),
                                )}
                              </select>
                            </label>
                          </>
                        ) : null}
                      </div>
                    </>
                  )}
                  {loadingDetail && <p role="status">A carregar detalhes…</p>}
                  {detail.kind === "erros" ? (
                    <ValidationDetails
                      detail={detail}
                      loading={loadingDetail}
                      loadPage={loadPage}
                    />
                  ) : detail.kind === "diferencas" ? (
                    <>
                      <p>
                        {(detail.data as ChangesResult).conjunto?.base_version
                          ? "Atualização em relação à versão base"
                          : Object.keys(
                                (detail.data as ChangesResult).conjunto ?? {},
                              ).length
                            ? "Importação inicial · sem versão anterior"
                            : "Operação histórica · classificação original preservada"}
                      </p>
                      <div className="table">
                        <table>
                          <thead>
                            <tr>
                              <th>Entidade</th>
                              <th>Alteração</th>
                              <th>Registos</th>
                            </tr>
                          </thead>
                          <tbody>
                            {changeSummary.map((r, i) => (
                              <tr key={i}>
                                <td data-label="Entidade">
                                  {entityLabel(String(r.entity))}
                                </td>
                                <td data-label="Alteração">
                                  {changeLabel(String(r.operation))}
                                </td>
                                <td data-label="Registos">
                                  {adminNumber(r.total)}
                                </td>
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                      <Pager
                        detail={detail}
                        loading={loadingDetail}
                        loadPage={loadPage}
                      />
                      {(
                        (detail.data as PagedResult).items as Record<
                          string,
                          unknown
                        >[]
                      ).map((r, i) => (
                        <details className="audit-record" key={i}>
                          <summary>
                            {entityLabel(
                              String(r.entity ?? r.entidade ?? "Registo"),
                            )}{" "}
                            ·{" "}
                            {changeLabel(
                              String(r.operation ?? r.operacao ?? ""),
                            )}{" "}
                            · registo {adminNumber(detail.inicio + i + 1)}
                          </summary>
                          <div className="change-comparison">
                            <section>
                              <h3>Antes</h3>
                              <AuditValue value={r.valor_anterior ?? null} />
                            </section>
                            <section>
                              <h3>Depois</h3>
                              <AuditValue value={r.valor_novo ?? null} />
                            </section>
                          </div>
                          <details>
                            <summary>Identificação e proveniência</summary>
                            <AuditValue
                              value={{
                                ...r,
                                valor_anterior: undefined,
                                valor_novo: undefined,
                              }}
                            />
                          </details>
                        </details>
                      ))}
                    </>
                  ) : detail.kind === "transformacoes" ? (
                    <>
                      <p>
                        Preparação auditada do candidato; os originais mantêm-se
                        intactos. As exclusões não confirmam preços comerciais e
                        o candidato é revalidado.
                      </p>
                      {preparation.map((r, i) => (
                        <details className="audit-record" key={i}>
                          <summary>{preparationLabel(r.kind)}</summary>
                          <p>{preparationPurpose(r.kind)}</p>
                          <AuditValue value={r.details} />
                        </details>
                      ))}
                      <Pager
                        detail={detail}
                        loading={loadingDetail}
                        loadPage={loadPage}
                      />
                      {(
                        (detail.data as PagedResult).items as Record<
                          string,
                          unknown
                        >[]
                      ).map((r, i) => (
                        <details className="audit-record" key={i}>
                          <summary>
                            {preparationLabel(String(r.reason))} ·{" "}
                            {entityLabel(String(r.entity))}
                          </summary>
                          <p>{preparationPurpose(String(r.reason))}</p>
                          <AuditValue value={r} />
                        </details>
                      ))}
                    </>
                  ) : (
                    <details open>
                      <summary>Informação da publicação</summary>
                      <AuditValue value={detail.data} />
                    </details>
                  )}
                  {detail.operationId && (
                    <details>
                      <summary>Identificador técnico da operação</summary>
                      <code>{detail.operationId}</code>
                    </details>
                  )}
                </div>
              </dialog>
            )}
          </>
        )}
      </div>
      {confirmation && (
        <dialog
          ref={confirmationDialog}
          className="confirm-box"
          aria-labelledby="confirm-title"
          onCancel={(e) => {
            if (busy) e.preventDefault();
            else setConfirmation(null);
          }}
        >
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!reason.trim()) return;
              const current = confirmation;
              void action(async () => {
                await current.run(reason.trim());
                setConfirmation(null);
              });
            }}
          >
            <h2 id="confirm-title">{confirmation.title}</h2>
            <p>{confirmation.description}</p>
            <label>
              Justificação
              <textarea
                ref={confirmationInput}
                required
                maxLength={2000}
                value={reason}
                onChange={(e) => setReason(e.target.value)}
              />
            </label>
            <div className="button-row">
              <button disabled={busy || !reason.trim()}>
                {busy ? "A guardar…" : "Confirmar decisão"}
              </button>
              <button
                type="button"
                className="secondary"
                disabled={busy}
                onClick={() => setConfirmation(null)}
              >
                Cancelar
              </button>
            </div>
            {message && <p role="alert">{message}</p>}
          </form>
        </dialog>
      )}
    </section>
  );
}
