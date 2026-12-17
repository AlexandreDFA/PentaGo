import { t } from "./i18n";
import { useEffect, useState } from "react";
import { api, sessionMutation } from "./http";
import { PlaceAutocomplete, type LocationValue } from "./PlaceAutocomplete";
import type { Account } from "./AccountPanel";
export type Favorite = {
  id_favorito: string;
  tipo_favorito: "PERCURSO" | "DESTINO";
  designacao: string;
  origem?: string;
  destino: string;
  preferencias?: {
    max_transbordos?: number;
    max_distancia_pe?: number;
    origem_nome?: string;
    destino_nome?: string;
  };
};
export function FavoritesPanel({
  account,
  origin,
  destination,
  originLabel,
  destinationLabel,
  draftRevision,
  transfers,
  walking,
  onUse,
  onLogin,
}: {
  account: Account | null;
  origin: string;
  destination: string;
  originLabel?: string;
  destinationLabel?: string;
  draftRevision?: number;
  transfers?: number;
  walking?: number;
  onUse: (favorite: Favorite, target?: "origin" | "destination") => void;
  onLogin: () => void;
}) {
  const [favorites, setFavorites] = useState<Favorite[]>([]),
    [name, setName] = useState(""),
    [message, setMessage] = useState(""),
    [busy, setBusy] = useState(false);
  const [favoriteOrigin, setFavoriteOrigin] = useState<LocationValue>({
    value: origin,
    label: originLabel ?? origin,
  });
  const [favoriteDestination, setFavoriteDestination] = useState<LocationValue>(
    { value: destination, label: destinationLabel ?? destination },
  );
  const [adding, setAdding] = useState(false);
  const [kind, setKind] = useState<"PERCURSO" | "DESTINO">("PERCURSO");
  useEffect(() => {
    setFavoriteOrigin({ value: origin, label: originLabel ?? origin });
  }, [origin, originLabel]);
  useEffect(() => {
    setFavoriteDestination({
      value: destination,
      label: destinationLabel ?? destination,
    });
  }, [destination, destinationLabel]);
  useEffect(() => {
    if (draftRevision) {
      setAdding(true);
      setKind("PERCURSO");
    }
  }, [draftRevision]);
  async function refresh() {
    const result = await api("/api/p4/favoritos");
    setFavorites(
      result.dados.favoritos.filter((f: Favorite) =>
        ["PERCURSO", "DESTINO"].includes(f.tipo_favorito),
      ),
    );
  }
  useEffect(() => {
    setFavorites([]);
    setMessage("");
    if (account) void refresh().catch((e) => setMessage((e as Error).message));
  }, [account?.id_conta]);
  useEffect(() => {
    const update = () => {
      if (account) void refresh().catch(() => {});
    };
    window.addEventListener("pentago:favorites-changed", update);
    return () =>
      window.removeEventListener("pentago:favorites-changed", update);
  }, [account?.id_conta]);
  async function save(kind: "PERCURSO" | "DESTINO") {
    setBusy(true);
    setMessage("");
    try {
      await sessionMutation("/api/p4/favoritos", {
        tipo_favorito: kind,
        designacao: name,
        ...(kind === "PERCURSO" ? { origem: favoriteOrigin.value } : {}),
        destino: favoriteDestination.value,
        preferencias: {
          max_transbordos: transfers,
          max_distancia_pe: walking,
          origem_nome: favoriteOrigin.label,
          destino_nome: favoriteDestination.label,
        },
      });
      setName("");
      setAdding(false);
      setMessage(t("Favorito guardado."));
      await refresh();
    } catch (e) {
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  async function remove(id: string) {
    setBusy(true);
    try {
      await sessionMutation("/api/p4/favoritos/" + id, undefined, "DELETE");
      await refresh();
      setMessage(t("Favorito removido."));
    } catch (e) {
      setMessage((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (!account)
    return (
      <div className="empty-state">
        <h2>{t("Os teus lugares, sempre à mão")}</h2>
        <p>{t("Inicia sessão para guardar percursos e destinos.")}</p>
        <button onClick={onLogin}>{t("Iniciar sessão")}</button>
      </div>
    );
  return (
    <section aria-label={t("Favoritos")}>
      <div className="section-heading">
        <h2>{t("Os meus locais e viagens")}</h2>
        <button className="secondary" onClick={() => setAdding((v) => !v)}>
          {adding ? t("Cancelar") : "+ Adicionar favorito"}
        </button>
      </div>
      {adding && (
        <div className="favorite-editor">
          <label>{t("Tipo de favorito")}<select
              value={kind}
              onChange={(e) =>
                setKind(e.target.value as "PERCURSO" | "DESTINO")
              }
            >
              <option value="PERCURSO">{t("Percurso")}</option>
              <option value="DESTINO">{t("Destino")}</option>
            </select>
          </label>
          {kind === "PERCURSO" && (
            <PlaceAutocomplete
              label={t("Origem")}
              value={favoriteOrigin}
              onChange={setFavoriteOrigin}
            />
          )}
          <PlaceAutocomplete
            label={t("Destino")}
            value={favoriteDestination}
            onChange={setFavoriteDestination}
          />
          <label>{t("Nome do favorito")}<input
              maxLength={100}
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={t("Por exemplo: Casa → Universidade")}
            />
          </label>
          <button
            disabled={
              busy ||
              !name.trim() ||
              !favoriteDestination.value ||
              (kind === "PERCURSO" && !favoriteOrigin.value)
            }
            onClick={() => void save(kind)}
          >{kind === "PERCURSO" ? t("Guardar percurso favorito") : t("Guardar destino favorito")}
          </button>
        </div>
      )}
      {message && <p role="status">{t(message)}</p>}
      {favorites.length === 0 ? (
        <div className="empty-state">
          <h3>{t("Ainda não tens favoritos")}</h3>
          <p>{t("Guarda um destino ou percurso para o reutilizares mais tarde.")}</p>
        </div>
      ) : (
        <div className="favorite-grid">
          {favorites.map((f) => (
            <article className="favorite-card" key={f.id_favorito}>
              <h3>{f.designacao}</h3>
              <p>{f.tipo_favorito === "PERCURSO" ? t("Percurso") : t("Destino")}</p>
              <div className="button-row">
                {f.tipo_favorito === "DESTINO" ? (
                  <>
                    <button onClick={() => onUse(f, "destination")}>{t("Como destino")}</button>
                    <button
                      className="secondary"
                      onClick={() => onUse(f, "origin")}
                    >{t("Como origem")}</button>
                  </>
                ) : (
                  <button onClick={() => onUse(f)}>{t("Planear viagem")}</button>
                )}
                <button
                  disabled={busy}
                  onClick={() => void remove(f.id_favorito)}
                >{t("Remover")}</button>
              </div>
            </article>
          ))}
        </div>
      )}
    </section>
  );
}
