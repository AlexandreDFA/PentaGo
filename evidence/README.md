# Evidências de validação do PentaGo

Esta pasta reúne as medições e resultados usados na avaliação do protótipo.

| Conjunto | Data e ambiente | Conteúdo |
|---|---|---|
| [Requisitos não funcionais](rnf/README.md) | 17 e 18 de dezembro de 2026; VM GCP e browser no Fedora | Índice dos 35 RNF, carga, interface, bilhética, recuperação, segurança e backup. |
| [Validação da entrega](final-validation/README.md) | 18 de dezembro de 2026; serviços isolados e browser | 136 unitários Java executados, 13 casos de integração e 58 testes frontend aprovados. |
| [Recombinação do pipeline](pipeline-recombination/README.md) | 18 de dezembro de 2026; Fedora com serviços isolados | Um caso adicional que compara o P7 original com o P7 acrescido de auditoria Kafka. |

Os ensaios foram executados em rondas distintas. A recombinação acrescenta um caso
de integração aos 13 anteriores. Não foi repetida uma bateria completa nesta
publicação. Os ficheiros apresentam a revisão e o âmbito de cada ronda.

O código da aplicação entregue foi validado na fonte local `74936bd` e publicado
no commit de entrega `a566b0a`. O ensaio de recombinação pertence à revisão local
`b102b3d` e não altera código de produção. `SOURCE_REVISION` continua a identificar
a fonte da aplicação da entrega original; as provas e o novo teste são acréscimos.

Cada pasta principal contém `SHA256SUMS`. Para verificar os ficheiros:

```bash
cd evidence/rnf
sha256sum -c SHA256SUMS
```

[PROVENANCE.json](PROVENANCE.json) regista os hashes dos originais e das cópias
publicadas e identifica a remoção de propriedades de ambiente, saídas de consola
JUnit e diretórios pessoais. Os resultados e as medições não foram alterados.
Não são publicados backups, dados pessoais, credenciais, cookies, chaves privadas
ou relatórios académicos. A existência de um log de backup não significa que o
próprio backup esteja neste repositório.
