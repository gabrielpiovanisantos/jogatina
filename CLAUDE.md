# Jogatina — backend

API do Jogatina: registro de partidas de Root, jogadores, mesas e dashboards (ranking, facções,
períodos). Kotlin 2.3, Spring Boot 4.1, JPA + Flyway, PostgreSQL 17. Repositório **público**:
nada de IP, chave, segredo ou detalhe de produção aqui. Branch principal: `master`.

Faz parte de um conjunto de repositórios trabalhado por sessões coordenadas: veja "Coordenação".

## Comandos
- Testes: `./gradlew test` (integração com Postgres real via Testcontainers; o `DOCKER_HOST` do
  Podman vem do settings global). Rode sempre antes de concluir e diga o total (ex.: 150/150).
- Rodar com banco: `docker compose up -d --build` (app 8080 + Postgres 5432; variáveis no `.env`,
  modelo em `.env.example`). O ambiente de dev completo, com o frontend, sobe pelo compose do
  `../frontend-jogatina`.
- Cache Redis: só com o perfil `redis` (`application-redis.yaml`); o padrão é `cache.type: none`.

## Convenções
- Pacotes por camada: `controllers/` → `services/` → `repositories/`, com `models/`, `dtos/`,
  `events/` e `cache/`. Consultas agregadas dos dashboards em `repositories/DashboardQueries.kt`
  (GROUP BY no banco, sem carregar entidades).
- Esquema só por migration Flyway nova (`V9__…` é a próxima); nunca editar uma existente.
  `ddl-auto: validate`. Migration que muda dados ganha teste próprio (ver `FactionNamesMigrationTest`).
- Toda ação que altera dados grava um evento no log só de inclusão (`events/EventLog.kt`, tabela
  `events` com trigger que recusa UPDATE/DELETE).
- Facções: catálogo em `services/FactionCatalog.kt` = as 13 oficiais em português
  (`services/Factions.kt`, ordem do manual) + as fan-made cadastradas por `POST /api/factions`
  (tabela `custom_factions`). Comparadas sem diferenciar maiúsculas e sem espaços nas pontas,
  gravando a grafia do catálogo; fora do catálogo → 400 no finish; nome repetido → 409.
- Hora pelo `Clock` injetado (o finish recusa datas no futuro, com tolerância de ~5 min).
- Testes de integração em `src/test/.../integration/`, um por funcionalidade; padrão Given/When/Then
  do CLAUDE.md global nos testes novos. `FrontendContractIntegrationTest` protege o contrato usado
  pelo frontend: se ele quebrar, a mudança afeta o outro repositório.
- Endpoints expostos no actuator: só health, info e prometheus.

## Coordenação (vale para todos os repositórios do Jogatina)
- Esta sessão só altera **este** repositório. Mudança que precisa de algo no frontend ou na infra
  (endpoint novo, contrato, DTO) vai para a sessão de coordenação, que registra em
  `../jogatina-coordenacao/REGISTRO.md` e delega. Ao iniciar, concluir ou travar uma tarefa, avise a coordenação.
- Contrato de API novo: feche-o e mande para a coordenação **antes** de implementar.
- Commit só quando o Gabriel pedir; push só com confirmação dele. **Push do backend antes do
  frontend** quando um depende do outro.
- Produção roda numa VM pequena (1 GB): dependência nova ou mudança de memória precisa ser
  comentada com a coordenação antes do deploy.
