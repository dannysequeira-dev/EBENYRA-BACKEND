# Authentication inventory at b7dae85

Read from code on 2026-12-29 by the repository reader and the main session. Paths are relative to the repository root.
Nothing was executed.

## How a request is authenticated today

| Fact | Where |
| --- | --- |
| A bearer token is compared by SHA-256 with digests in configuration; two digests allow rotation; expiry is optional | `infrastructure/platform/java/.../ServiceAuthFilter.java:88-115` |
| The result is `Caller(name, permissions, scopes, allScopes)`; `scope(tenant, book)` is the only way to a scope | `infrastructure/platform/java/.../Caller.java:13-35` |
| Exact paths may authenticate themselves; only the live gateway may declare one, and the architecture gate holds that | `.../SelfAuthenticatedPath.java`; `tests/architecture/.../ArchitectureRules.java:896-907` |
| Sensitive permissions need explicit scopes; some pairs may not be held together | `.../CallerPolicy.java` |
| The API gateway authenticates the token, checks the audience permission, and forwards the **same token** | `services/api-gateway/.../GatewayController.java`, `domain/Routes.java` |
| No JOSE, OAuth, Spring Security, WebAuthn or Argon2 dependency exists | search of all POM, Java and YAML files: no match |

## Findings that shape the design

| # | Finding | Evidence | Consequence |
| --- | --- | --- | --- |
| F1 | No person exists. One `player` credential stands for all players and one `operations` credential for all staff | `api-gateway.yml:50-63` | Attribution, limits and revocation are per credential |
| F2 | The digest of `operations` is the same in the gateway and in all nine catalogue services, so the token has no audience: whoever receives it can use it at the others | `deploy/compose.sandbox.yaml` lines 225, 251, 271, 299, 321, 351, 385, 413, 451, 477 | Delegated contexts are bound to one service; each caller gets one credential for each target |
| F3 | Workload tokens are also shared across targets: `transactions` at Wallet and Ledger; `market-publication` at S07, S10 and S12; `pricing-engine` at S07, S10 and S11; others | the same file, for example lines 129 and 144, 273, 453, 481 | Separate them for the nonfinancial services; the financial pair is reported and not changed |
| F4 | Every stored actor is text and is filled with the workload name, in all services that store one | for example `trading_operations/V1__instructions.sql:35`, `market_publication/V1__event_board.sql:25`, `pricing_engine/V1__prices.sql:8` | New columns for the originator; old rows keep their value and are never reinterpreted |
| F5 | S13 calls S10, S12 and S14 with its own token and passes no trader | `services/trading-operations/.../adapter/out/http/*.java` | Attribution fields are added to those contracts |
| F6 | S14 accepts some commands only if the caller is named `trading-operations` or is the named source | `InvalidationController.java:49,78` | The workload name cannot be replaced by a person |
| F7 | S13 checks that the stored author of a follow rule is still a configured caller, in `FollowGuard`, inside a transaction | `FollowGuard.java:17-32`; `TradingOperationsConfiguration.java:123-132,252` | The check needs evidence fetched before the transaction |
| F8 | S06, S07 and S10 authorize one book and change data of the tenant. Their tables have no `book_id` | `CatalogController.java:203`; `event_lifecycle/V1__events.sql`, `market_catalog/V1__markets.sql`; `EventController.java:204-208`, `DefinitionController.java:145-148`, `MarketController.java:167-169` (S07 and S10 found in the final review) | Permissions need a scope kind; events and markets are `TENANT` |
| F9 | S11 lets one principal write and approve a model: nothing compares author and approver | `ModelService.java:101-122`; `probability-model.yml:64` | D012-17 |
| F10 | Wallet and Transactions refuse the same principal as requester and approver, in code and in the database, comparing credential names | `Wallet.java:223-229`; `ResumeRequest.java:10-12` | Two credentials are not two people. Unchanged here; recorded as a gap |
| F11 | `Outbox` needs tenant and book; S06 stores tenant-only facts in a table of its own | `infrastructure/outbox/.../Outbox.java:38-67`; `JdbcCatalogFacts.java:38-52` | S01 and S02 follow S06; the shared outbox is not changed |
| F12 | Wallet has a configured caller `player-account` with `wallet:open` and is unique by tenant, book, `player_ref` and currency | `wallet.yml:95-99`; `V1__wallet.sql:7,14` | A player account identifier fits `player_ref`. D012-11 |
| F13 | Staff scopes, player scopes and workload scopes are static lists read at start | `ServiceAuthProperties.java` | A new book needs a rollout before activation |
| F14 | Commands name tenant and book in the JSON body, which the gateway does not read; it checks only the query | `GatewayController.java:89-104` | A scope header, compared by the owner with the body |
| F15 | S13 requires `trading:publish` only when the body asks for publication | `TradingController.java:114-118` | A context carries required and optional permissions |

## Realtime sessions today

| Fact | Where |
| --- | --- |
| Table `realtime_session` with caller, credential digest, ticket digest, expiry, redemption, revocation and audience | `experience_query/V8__realtime_session.sql`, `V11__ticker_sessions.sql` |
| A ticket is redeemed by one conditional update | `JdbcSessionStore.java:63-69` |
| Ticket 30 s, session 5 min, 200 live sessions of a caller in a book | `SessionService.java:26-28` |
| Each use asks whether the credential still has the permission and the book, against configuration | `ConfiguredIssuers.java:26-36` |
| The live gateway reads every second by session identifier; S35 checks audience and scope | `HttpLiveViews.java:60-106`; `StreamController.java:50-72` |
| A connection has one tenant and one book; at most 8 subscriptions | `LiveService.java:35,169-188` |

## Recovery and operation today

| Fact | Where |
| --- | --- |
| The coordinated recovery covers ledger, wallet, transactions and reconciliation | `scripts/dr/lib.sh:29` |
| Drilled in the catalogue cluster: sports_catalog, event_lifecycle, market_catalog, market_publication, experience_query | `scripts/catalog-smoke.sh:110`; `scripts/check-facts-drill.sh:142-190` |
| Not drilled: probability_model, pricing_engine, sports_feed_adapter, trading_operations | no occurrence found |
| Published ports: 8085, 8086 and 3000, loopback only; all networks but `edge` are internal | `deploy/compose.sandbox.yaml:422,436,525,531-539` |
| No alert or panel on refused authentication, sessions or authorization | `deploy/observability/alerts.yml` |

## Where a new service is registered

Root `pom.xml:32-47`; `docs/architecture/service-profiles.json`; `RegistryTest` and
`ModuleGraph.EXECUTABLE_INFRASTRUCTURE` (`ModuleGraph.java:81-97`) in `tests/architecture`; `compose.yaml:25`;
`deploy/compose.sandbox.yaml:200` and a service block; `scripts/check-images.sh:9`; `services/<name>/Dockerfile`;
`deploy/observability/prometheus.yml:6-24`.

## Tests that pin behaviour which this spec changes

`ServiceAuthFilterTest`; `ApiGatewayTest`, `GatewayServiceTest`; `SessionServiceTest`; `WebSocketGatewayTest`,
`LiveServiceTest`; `ExperienceQueryIT` and the other tests of `tests/catalog-e2e`; the open-path rule and its fixture
in `tests/architecture`.
