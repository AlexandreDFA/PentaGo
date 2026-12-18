# PentaGo

Aplicação de mobilidade para planear viagens, consultar linhas e horários,
visualizar percursos e veículos, guardar favoritos e obter bilhetes simulados.
Inclui uma área de gestão dos dados de transporte.

Os pagamentos e bilhetes são académicos e não têm validade comercial.

## Requisitos

- **Linux de 64 bits, arquitetura x86_64**, também designada **AMD64**. Funciona
  com processadores Intel ou AMD compatíveis; estes nomes não significam ARM64.
- Docker com Docker Compose v2 e acesso do utilizador ao Docker.
- Referência para utilização local: 4 CPU, 16 GB de RAM e 60 GB de disco livre.
- Internet para descarregar dependências, imagens e dados dos operadores.
- Bash, Git, curl, jq, OpenSSL, tar, bzip2, flock, procps e utilitários GNU habituais.

Em Windows, executar dentro de uma distribuição Linux no WSL2, com integração
Docker ativada. Guardar o projeto numa pasta do Linux, fora de `/mnt/c`.
O desenvolvimento foi realizado em Linux x86_64; WSL2 não foi validado separadamente.

**Não é necessário instalar Java, Maven, Node.js ou Kubernetes no computador.**
O instalador utiliza contentores e obtém as ferramentas necessárias.

## Instalar e abrir

1. Extrair `PentaGo.zip`.
2. Abrir um terminal na pasta `pentago` extraída.
3. Executar:

```bash
bash iniciar.sh
```

A primeira instalação descarrega as dependências, compila a aplicação, cria
os serviços e gera novas credenciais e certificados. Pode demorar alguns minutos.
Não iniciar outra instalação PentaGo na mesma máquina em simultâneo.
Copiar a pasta não cria um cluster independente: mesmo parado, um cluster
`pentago` de outra pasta será recusado. Para uma instalação de raiz separada,
usar outra máquina/VM ou um ambiente Docker sem esse cluster.

Quando o arranque terminar, abrir **https://localhost:18080**.
Na primeira abertura o browser pode avisar que a ligação não é privada, porque
o certificado é emitido por uma CA local criada nesta instalação. Para confiar
no HTTPS local, importar o certificado público `.local/tls/ca.crt` nas
autoridades de confiança do browser ou do sistema (em alternativa, continuar
apenas para localhost no aviso do browser). Não partilhar as chaves privadas
nem os restantes ficheiros de `.local/`.

Conta inicial do Gestor:

```text
Utilizador: gestor
Palavra-passe: pentago26
```

Para utilizar favoritos e bilhetes como passageiro, criar uma conta pela interface.

Numa máquina com 32 GB de RAM, pode selecionar-se o perfil servidor na primeira
instalação: `PENTAGO_DEPLOYMENT_PROFILE=server bash iniciar.sh`. Numa máquina remota,
o endereço local tem de ser disponibilizado ao browser por SSH ou por uma entrada
HTTPS configurada para essa máquina; o ZIP não inclui um domínio ou túnel público.

## Primeiros dados

Os feeds de transporte, os dados territoriais e o OSM são obtidos automaticamente.
**Não é necessário copiar manualmente o ficheiro minho.osm.pbf.**

Entrar como Gestor, abrir **Dados** e acompanhar as aquisições. Consultar os
detalhes, aprovar as propostas válidas e acompanhar a publicação. A construção
do motor de percursos é automática; a aprovação dos dados pertence ao Gestor.
Viagens e Rede só ficam disponíveis depois da primeira publicação ativa.

Depois das aprovações, selecionar **Publicar aprovadas agora** na área Dados e
confirmar o pedido. A publicação só fica ativa depois da preparação e verificação
do motor de percursos; a interface apresenta o progresso e eventuais falhas.

As atualizações posteriores preservam os dados publicados enquanto uma nova
versão é preparada. Falhas dos fornecedores ficam registadas no Histórico.
Preços ou posições desconhecidos não são inventados; uma tarifa incompleta
impede a compra simulada.

## Emails de teste

O Mailpit permite consultar os emails gerados, incluindo recuperação de conta
e bilhetes. Num segundo terminal, na mesma pasta, executar:

```bash
scripts/local-kubectl.sh port-forward --address 127.0.0.1 service/mailpit 18025:8025
```

Manter o terminal aberto e aceder a **https://localhost:18025**, confiando no
mesmo certificado público da instalação. Estes emails não são enviados à Internet.

## Parar e retomar

Executar na pasta da instalação:

```bash
bash scripts/local-control.sh stop
bash scripts/local-control.sh start
```

Os dados são preservados. Não apagar nem mover a pasta da instalação depois
do arranque: os volumes e a configuração são guardados em `.local/`.
Para consultar o estado: `bash scripts/local-control.sh status`.

## Código, dependências e testes

O backend usa Java, Maven, Spring Boot, Camel e Kafka, com MySQL e MOTIS.
O frontend usa React e MapLibre. As dependências e versões estão declaradas nos
ficheiros `pom.xml`, `frontend/package.json`, `frontend/package-lock.json` e na
configuração das imagens. **O ZIP não contém bibliotecas já descarregadas**;
estas são obtidas automaticamente durante a instalação.

`mvnw` e `mvnw.cmd` são os lançadores do Maven Wrapper para Linux e Windows.
Permitem desenvolvimento direto com a versão de Maven definida no projeto;
não são necessários para o arranque normal, que utiliza `iniciar.sh` e Docker.

Os testes unitários são executados durante a compilação inicial. Para os repetir:

```bash
bash scripts/maven.sh test
```

Para testes de integração com serviços e dados isolados:

```bash
bash scripts/maven.sh --integration verify
```

Casos opcionais que exigem ficheiros GTFS reais ou benchmarks manuais podem ser
ignorados quando esses dados não acompanham o pacote; os restantes usam fixtures.

O pacote inclui o código-fonte, testes, migrações e configuração. Não inclui
documentos académicos, histórico Git, segredos ou dados da instalação do autor.
`SOURCE_REVISION` identifica a origem do código e `SHA256SUMS` permite verificar
os ficheiros recebidos. Os auxiliares que dependem do histórico Git destinam-se
ao checkout de desenvolvimento; não são necessários à instalação por ZIP.

## Evidências de validação

As medições, resultados dos testes e provas de recombinação estão organizados em
[evidence/README.md](evidence/README.md), com um índice por requisito e checksums.

- [Requisitos não funcionais](evidence/rnf/README.md).
- [Validação da entrega](evidence/final-validation/README.md).
- [Recombinação do pipeline P7](evidence/pipeline-recombination/README.md).

O teste de recombinação foi acrescentado a `tests/foundation/`; não altera os
filtros nem o funcionamento da aplicação. `SOURCE_REVISION` continua a identificar
a fonte da aplicação da entrega original. As revisões e condições das rondas de
teste estão identificadas nos respetivos diretórios de evidência.
