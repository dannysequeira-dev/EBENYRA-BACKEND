# tenancy-policy (S01): operation

Synthetic sandbox only (Spec 012 C1). No production, availability or recovery-objective claim.

## Configuration

| Setting | Meaning |
| --- | --- |
| `EBENYRA_DB_URL`, `EBENYRA_DB_APP_PASSWORD`, `EBENYRA_DB_OWNER_PASSWORD` | database `db_tenancy_policy` |
| `EBENYRA_SECURITY_EPOCH_FLOOR` | lowest stored epoch with which the service opens; no default, at least 1 |
| `EBENYRA_IDENTITY_URL`, `_TOKEN` | S02: witness, standing authority, administrator count, operator-change question, signing keys; without it no context is accepted and no change is approved |
| `EBENYRA_IDENTITY_EPOCH_FLOOR` | lowest epoch of S02 whose contexts are accepted, default 1 |
| `EBENYRA_CALLER_EDGE_SHA256` | digest of the delegating caller; it holds nothing of its own |
| `EBENYRA_CALLER_IDENTITY_SHA256` | digest of the token of S02 (`directory.read`, `subject-security.read`) |
| `EBENYRA_CALLER_PLAYER_ACCOUNT_SHA256` | digest of the token of S03 (`directory.read`) |
| `ebenyra.tenancy.rollout-workloads` | serving workloads to attest before an activation |
| `ebenyra.tenancy.max-books-per-tenant`, `max-books` | 100 and 500; never above 500 |

Outside an isolated sandbox the service needs TLS (`server.ssl.*`).

## Run and verify

- `sh scripts/check-local.sh`: build, static analysis, architecture and real-PostgreSQL tests (`tests/identity-e2e`).
- `sh scripts/check-images.sh`: image, sandbox boot and `scripts/tenancy-smoke.sh`.

## Restore

1. Stop the service.
2. **Raise the floor first**: set `EBENYRA_SECURITY_EPOCH_FLOOR` above every epoch that any copy has held.
3. Restore the database. Dumps are taken by `tenancy_policy_backup` with `pg_dump --enable-row-security`; restore
   them with a role that bypasses row-level security.
4. Start the service. It is closed: health and metrics answer, commands and reads answer `503 CLOSED_MODE`.
5. As `tenancy_policy_owner`: `UPDATE security_epoch SET epoch = <floor>`. The runtime role cannot do this.
6. The service opens the new epoch: it rewrites the directory, distrusts verified hosts, blocks every publication
   fence and voids pending requests. Tenants and books stay unusable until two people confirm each one again: a
   person with `tenancy:book.activate` requests and another with `tenancy:change.approve` decides. S02 permits these
   two permissions, and no other beyond the protective ones, on an unconfirmed book.

No deployed path lets a person command S01: S02 signs contexts only for a configured presenter with a signing key, and
the gateway comes in C5. Platform policy publication and tenant reactivation have no holder in the role templates.

The floor is configuration outside the database: a restore that rolls back both is not detected.

## When something fails

| Symptom | Meaning | Action |
| --- | --- | --- |
| `503 CLOSED_MODE`, alert `TenancyClosed` | epoch missing, unreadable or below the floor | follow the restore procedure |
| `503 AUTHORITY_UNAVAILABLE` | S02 did not confirm the requester, the administrators or the operator change | check S02 and its credential |
| `409 PRINCIPAL_NAMESPACE` | one of requester and approver acts for the platform, the other for a tenant | decide from the same kind of scope |
| alert `TenancyIdentityHistoryDiffers` | the security history of S02 differs from the witnessed one | treat as an undeclared restore of S02 |
| `503 PROOF_UNAVAILABLE` | no proof can be read | expected while no resolver is connected |
| `409 BOOK_NOT_READY` | the message names the unmet conditions | meet them; nothing was written |
| `409 BOOK_LIMIT` | a tenant has 100 books or the deployment 500 | none within C1 |
| `409 CLAIM_EXPIRED` | a host claim waited more than 7 days | release it and bind again |
| `409 INSTANT_NOT_SETTLED` | the asked instant is less than 5 s old | ask again |
| alert `TenancyDomainFailing` | a host binding failed its proof | check the DNS record of the tenant |
| `500 UNKNOWN` | the outcome is not known | repeat with the same idempotency key |

The answer of a completed command is stored with it, so a repeat after a lost response is safe.
