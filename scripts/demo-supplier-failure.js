// Run in the browser console at PentaGo, already authenticated as Gestor.
// Creates ONE explicitly labelled simulation; never contacts a supplier.
(async () => {
  const feed = window.prompt("Fonte para registar a simulação (cp, tub, ave, gmr, fml, bcl, cav-l1, cav-l2):", "cp");
  if (feed === null) return;
  if (!/^[a-z0-9-]{1,40}$/.test(feed)) throw new Error("Identificador de fonte inválido");
  async function read(url) {
    const response = await fetch(url, { credentials: "same-origin" });
    if (!response.ok) throw new Error(`Não foi possível autenticar o pedido (${response.status})`);
    return response.json();
  }
  const p6 = await read("/p6/csrf");
  const p7 = await read("/api/admin/csrf");
  const response = await fetch(`/api/admin/importacoes/${encodeURIComponent(feed)}/simular-indisponibilidade`, {
    method: "POST",
    credentials: "same-origin",
    headers: { [p6.header]: p6.token, [p7.header]: p7.token },
  });
  const result = await response.json();
  if (!response.ok) throw new Error(result.mensagem ?? result.message ?? `Pedido recusado (${response.status}); consulta o Histórico antes de repetir`);
  console.info("Simulação criada:", result.id_lote, "— aguarda cerca de 35 s mais o tempo de fila e consulta Dados → Histórico. Não executar novamente.");
})().catch(error => console.error(error.message));
