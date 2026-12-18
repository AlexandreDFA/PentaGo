# Validação da entrega de 18 de dezembro de 2026

Fonte local `74936bd`; commit GitHub original `a566b0a`.

| Grupo | Resultado |
|---|---|
| Java unitário | 137 casos registados: 136 executados com sucesso e um benchmark manual ignorado. |
| Integração | 13 casos em 11 classes, sem falhas, erros ou casos ignorados. |
| Frontend | 58 testes aprovados e build aprovado. |
| Auxiliares | 12 testes aprovados. |
| Browser | Desktop e largura móvel, temas claro e escuro, frontend final com APIs GCP existentes. |

`results.json` conserva o resumo da ronda. Os ficheiros `*-results.log` são
excertos dos runners e preservam nomes, contagens e resultados. Os nomes de
classes referem-se aos testes existentes em `apps/`, `modules/` e `tests/`.

Esta ronda não instalou os backends finais na VM. Uma estimativa GCP respondeu
503 no smoke e ficou com preço por confirmar; essa observação está no resumo.
Os testes de backend foram executados separadamente em serviços isolados.

A recombinação está em `../pipeline-recombination/` e é um caso de integração
adicional, executado depois desta ronda. Não altera estas contagens históricas.
