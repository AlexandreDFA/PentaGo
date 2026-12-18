# Recombinação do pipeline P7

## Objetivo e resultado

Demonstrar a inserção de um filtro sem alterar a implementação dos restantes.
Um caso de integração executado em 18/12/2026 passou em 68,96 s, comparando duas
composições com F1–F5 reais, Kafka, MySQL e um fornecedor HTTP sintético.

```text
Original:    F4 → aptos → F5
Recomposta:  F4 → aptos → Auditoria → aptos-auditados → F5
```

As duas produziram uma proposta pendente: 8 inserções, 0 modificações e 0 eliminações.
Com a auditoria parada, F4 publicou o veredito e F5 não criou a proposta. Após a
retoma, o fluxo concluiu. O SHA-256 e o identificador da mensagem foram preservados.
Uma mensagem v3 foi rejeitada nas duas composições, sem proposta adicional.

O novo filtro e a alteração do conector de entrada de F5 existem exclusivamente
na configuração do teste. A aplicação mantém os cinco filtros e os seus contratos.
A auditoria não consulta SQL nem chama outros filtros. Confirma o consumo após
publicar no Kafka; não é uma garantia de entrega exatamente uma vez.

## Ficheiros

| Ficheiro | Finalidade |
|---|---|
| `original.json`, `recombined.json` | Resultados reais das duas composições. |
| `result.json`, `junit.xml` | Asserções consolidadas e resultado do runner. |
| `execution.log` | Excerto do log com o bloqueio, reencaminhamento e conclusão. |
| `code.diff` | Diff do novo teste em relação ao checkpoint local anterior. |
| `topology.diff` | Comparação dos conectores das duas composições. |
| `production-unchanged.txt` | Verificação de ausência de alterações à produção na revisão local. |
| `composicoes.png`, `composicoes.svg` | Diagrama das duas composições. |
| `commit.txt` | Revisão local do ensaio: b102b3d. |

O histórico da fonte local e o histórico público da entrega são distintos.
Os hashes locais do diff não implicam que esses commits estejam no GitHub.
O diff é autónomo e o teste está publicado em
[`PipelineRecombinationIT.java`](../../tests/foundation/src/test/java/pt/uminho/pentago/foundation/PipelineRecombinationIT.java).
Na entrega pública, pode também verificar-se a ausência de alterações à produção:

```bash
git diff --exit-code a566b0a HEAD -- apps modules common-contracts infrastructure
```

## Reprodução

Na raiz do repositório, com Docker disponível:

```bash
bash scripts/maven.sh --integration -pl tests/foundation -am   -Dtest=NoSelectedUnitTests -Dsurefire.failIfNoSpecifiedTests=false   -Dit.test=PipelineRecombinationIT -Dfailsafe.failIfNoSpecifiedTests=false   -Dpentago.recombination.evidence-dir=/workspace/.local/validation/p7-recombination   test-compile failsafe:integration-test failsafe:verify
```

A opção é `it.test`, com minúsculas. O teste cria e termina os seus contentores;
não precisa de iniciar o cluster, não contacta operadores e não constrói MOTIS.
Os tempos das composições incluem o arranque dos serviços e não são um benchmark.
