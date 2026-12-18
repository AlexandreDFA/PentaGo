# Evidências dos requisitos não funcionais

## Rondas e leitura dos resultados

- `gcp-load/`: ronda iniciada em 17/12/2026 às 16:54 UTC, revisão `95fc1ffd`.
  O ensaio HTTP executou 8 760 pedidos sem erros/cancelamentos. A API já tinha
  três réplicas disponíveis, com HPA mínimo e máximo fixados em três nesta ronda.
- `browser/`: 30 pesquisas sequenciais em Chromium no Fedora contra o HTTPS da
  VM GCP, com cache quente. Os campos `when` são as partidas consultadas, não a
  data de execução. Os tempos do mapa são medidos depois de chegar a resposta.
- `ticketing-and-recovery/`: complementos recolhidos na VM em 17/12/2026 às
  17:51 UTC, revisão `c2be12bf`. Serviços reais em contentores isolados; P1
  sintético nas compras. Recuperação cronometrada de JVM, sem reconstrução do cluster.
- `security-and-backup/`: resultados de TLS, certificados e restauro SQL isolado.
- `junit/`: casos de teste, durações e resultados, sem propriedades de ambiente
  ou saídas de consola. Os nomes completos permitem localizar os testes no código.

`initial-verifier-results.json` preserva os estados automáticos da primeira ronda,
incluindo PARCIAL/PENDENTE. `consolidated-results.json` é uma consolidação posterior
do grupo, que incorpora os complementos e observações comunicadas pela equipa.
Os registos históricos não foram reescritos para mudar os seus resultados.
As referências internas do relatório inicial conservam os nomes dos ficheiros
de origem; o índice abaixo liga diretamente às cópias publicadas.

A consolidação apresenta 34 resultados «Passou» para os cenários descritos e RNF11
pendente. As observações de importação em 17 min 42 s, uso por três pessoas e
referência média planeada de 30 utilizadores estão em `team-observations.json`.
Não são novas medições instrumentadas. O documento de consolidação explica o
âmbito de cada resultado, incluindo os testes móveis e a observação mensal.

## Índice por requisito

| RNF | Requisito | Evidências |
|---|---|---|
| RNF01 | Pesquisa textual | [browser-timing.json](browser/browser-timing.json) |
| RNF02 | Cálculo multimodal | [load.json](gcp-load/load.json) |
| RNF03 | Consulta de informação | [load.json](gcp-load/load.json) |
| RNF04 | Visualização cartográfica | [browser-timing.json](browser/browser-timing.json) |
| RNF05 | Emissão e envio de bilhetes | [ticketing-timing.json](ticketing-and-recovery/ticketing-timing.json) |
| RNF06 | Confirmação do pedido de bilhete | [ticketing-timing.json](ticketing-and-recovery/ticketing-timing.json) |
| RNF07 | Importação e validação | [sql-observations.json](gcp-load/sql-observations.json), [team-observations.json](team-observations.json) |
| RNF08 | Utilização simultânea | [load.json](gcp-load/load.json), [resources.log](gcp-load/resources.log) |
| RNF09 | Escalabilidade da carga | [load.json](gcp-load/load.json), [team-observations.json](team-observations.json) |
| RNF10 | Sobrecarga controlada | [query-recovery.json](ticketing-and-recovery/query-recovery.json) |
| RNF11 | Disponibilidade mensal | [team-observations.json](team-observations.json) |
| RNF12 | Isolamento de falhas externas | [pt.uminho.pentago.foundation.SupplierFailureIT.xml](junit/pt.uminho.pentago.foundation.SupplierFailureIT.xml), [pt.uminho.pentago.ticketing.JourneyConfirmationTest.xml](junit/pt.uminho.pentago.ticketing.JourneyConfirmationTest.xml) |
| RNF13 | Tentativas de recuperação | [pt.uminho.pentago.foundation.SupplierFailureIT.xml](junit/pt.uminho.pentago.foundation.SupplierFailureIT.xml) |
| RNF14 | Recuperação do serviço | [query-recovery.json](ticketing-and-recovery/query-recovery.json) |
| RNF15 | Integridade das atualizações | [pt.uminho.pentago.foundation.PublicationBatchesIT.xml](junit/pt.uminho.pentago.foundation.PublicationBatchesIT.xml) |
| RNF16 | Integridade da bilhética | [pt.uminho.pentago.foundation.TicketingFlowIT.xml](junit/pt.uminho.pentago.foundation.TicketingFlowIT.xml), [pt.uminho.pentago.foundation.PendingPaymentIT.xml](junit/pt.uminho.pentago.foundation.PendingPaymentIT.xml) |
| RNF17 | Cópias de segurança recuperáveis | [backup-restore.log](security-and-backup/backup-restore.log) |
| RNF18 | Atualidade dos dados programados | [sql-observations.json](gcp-load/sql-observations.json) |
| RNF19 | Atualidade dos avisos disponíveis | [http-observations.json](gcp-load/http-observations.json), [pt.uminho.pentago.alerts.StopPredictionsTest.xml](junit/pt.uminho.pentago.alerts.StopPredictionsTest.xml) |
| RNF20 | Transparência dos dados | [pt.uminho.pentago.alerts.ServiceInformationTest.xml](junit/pt.uminho.pentago.alerts.ServiceInformationTest.xml) |
| RNF21 | Integração de operadores | [pt.uminho.pentago.foundation.NetworkQueriesIT.xml](junit/pt.uminho.pentago.foundation.NetworkQueriesIT.xml), [pt.uminho.pentago.planning.MotisTripIdTest.xml](junit/pt.uminho.pentago.planning.MotisTripIdTest.xml) |
| RNF22 | Comunicações cifradas | [tls-results.jsonl](security-and-backup/tls-results.jsonl), [pt.uminho.pentago.foundation.EncryptedTransportIT.xml](junit/pt.uminho.pentago.foundation.EncryptedTransportIT.xml) |
| RNF23 | Proteção de dados pessoais | [pt.uminho.pentago.foundation.AccountsFavoritesIT.xml](junit/pt.uminho.pentago.foundation.AccountsFavoritesIT.xml), [pt.uminho.pentago.accounts.AccountErasureTest.xml](junit/pt.uminho.pentago.accounts.AccountErasureTest.xml) |
| RNF24 | Novas fontes e municípios | [pt.uminho.pentago.ingestion.preparation.ConfigurableScopeTest.xml](junit/pt.uminho.pentago.ingestion.preparation.ConfigurableScopeTest.xml) |
| RNF25 | Continuidade durante as atualizações | [query-recovery.json](ticketing-and-recovery/query-recovery.json), [pt.uminho.pentago.foundation.PublicationBatchesIT.xml](junit/pt.uminho.pentago.foundation.PublicationBatchesIT.xml) |
| RNF26 | Testabilidade das falhas | [pt.uminho.pentago.foundation.SupplierFailureIT.xml](junit/pt.uminho.pentago.foundation.SupplierFailureIT.xml) |
| RNF27 | Aprendizagem da aplicação | [team-observations.json](team-observations.json) |
| RNF28 | Clareza das mensagens | [pt.uminho.pentago.app.mobility.ConnectionsErrorsTest.xml](junit/pt.uminho.pentago.app.mobility.ConnectionsErrorsTest.xml), [team-observations.json](team-observations.json) |
| RNF29 | Eficiência de utilização | [pt.uminho.pentago.foundation.AccountsFavoritesIT.xml](junit/pt.uminho.pentago.foundation.AccountsFavoritesIT.xml) |
| RNF30 | Prevenção de erros | [pt.uminho.pentago.planning.PlanningServiceTest.xml](junit/pt.uminho.pentago.planning.PlanningServiceTest.xml), [frontend-tests.log](frontend-tests.log) |
| RNF31 | Legibilidade da interface | [browser-timing.json](browser/browser-timing.json), [results.json](../final-validation/results.json) |
| RNF32 | Coerência da informação | [pt.uminho.pentago.foundation.NetworkQueriesIT.xml](junit/pt.uminho.pentago.foundation.NetworkQueriesIT.xml), [query-recovery.json](ticketing-and-recovery/query-recovery.json) |
| RNF33 | Previsibilidade dos resultados | [http-observations.json](gcp-load/http-observations.json) |
| RNF34 | Manutenibilidade | [pt.uminho.pentago.foundation.ArchitectureTest.xml](junit/pt.uminho.pentago.foundation.ArchitectureTest.xml) |
| RNF35 | Compatibilidade móvel | [results.json](../final-validation/results.json), [frontend-tests.log](frontend-tests.log) |
