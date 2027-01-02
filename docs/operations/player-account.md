# player-account (S03): operation

Synthetic sandbox only (Spec 012 C4). No production, availability or recovery-objective claim.

## Configuration

| Setting | Meaning |
| --- | --- |
| `EBENYRA_DB_URL`, `EBENYRA_DB_APP_PASSWORD`, `EBENYRA_DB_OWNER_PASSWORD` | database `db_player_account` |
| `EBENYRA_SECURITY_EPOCH_FLOOR` | lowest stored epoch with which the service opens; no default, at least 1 |
| `EBENYRA_IDENTITY_URL`, `_TOKEN` | S02: witness, security facts, standing authority, signing keys; without it no context is accepted |
| `EBENYRA_IDENTITY_EPOCH_FLOOR` | lowest epoch of S02 whose contexts and declared recoveries are accepted, default 1 |
| `EBENYRA_TENANCY_URL`, `_TOKEN` | S01: state and registration policy of a book; without it nobody joins |
| `EBENYRA_TERMS_VERSION` | the terms a player accepts on joining; the same value as in S02 |
| `EBENYRA_CALLER_IDENTITY_SHA256` | digest of the token of S02 (`account.lookup`, `subject-security.read`) |
| `EBENYRA_CALLER_EDGE_SHA256` | digest of the delegating caller; it holds nothing of its own |
| `EBENYRA_CALLER_RECOVERY_OPERATOR_SHA256` | digest of the caller that hands over a clearing statement |
| `EBENYRA_ENVIRONMENT`, `EBENYRA_DEPLOYMENT` | named by a clearing statement; empty, nothing is cleared |
| `EBENYRA_PROFILE_KEY_1` | base64 key of 32 bytes for private fields; without it none is written or revealed |
| `EBENYRA_ELIGIBILITY_S04_URL`, `_S05_URL`, `_S18_URL` | none of these services exists; unset answers `UNAVAILABLE` |

Outside an isolated sandbox the service needs TLS (`server.ssl.*`). Custody and rotation of the profile key in
production are open (RB-2): losing the key loses every private field.

## Run and verify

- `sh scripts/check-local.sh`: build, static analysis, architecture and real-PostgreSQL tests (`tests/identity-e2e`).
- `sh scripts/check-images.sh`: image, sandbox boot and `scripts/player-account-smoke.sh`.

## Backup

`pg_dump --enable-row-security` as `player_account_backup`. The dump holds sealed private fields, not the key; keep
both, apart. Restore with a role that bypasses row-level security.

## Restore

1. Stop the service.
2. **Raise the floor first**: set `EBENYRA_SECURITY_EPOCH_FLOOR` above every epoch that any copy has held.
3. Restore the database.
4. Start the service. It is closed: health and metrics answer, everything else answers `503 CLOSED_MODE`.
5. As `player_account_owner`: `UPDATE security_epoch SET epoch = <floor>`. The runtime role cannot do this.
6. The service opens the new epoch. Every account of an earlier epoch is on hold. Every account, also one opened from
   now on, answers `PROTECTION_UNKNOWN`: no eligibility is a permission until a copy of the protections outside this
   database exists, which is not built.
   Account numbers continue in the block of the new epoch, so none is given twice.

**Release blocker.** A hold is released by two people with `players:recovery.release`, and no role template holds that
permission. Until the owner assigns it, a restored account stays on hold.

After a restore of S02, its import reads the player security facts that S03 copied
(`/internal/v1/player-accounts/subject-security`) as well as those of S01; while either has not answered in full, S02
admits nothing.

The floor is configuration outside the database: a restore that rolls back both is not detected.

## When something fails

| Symptom | Meaning | Action |
| --- | --- | --- |
| `503 CLOSED_MODE`, alert `PlayersClosed` | epoch missing, unreadable or below the floor | follow the restore procedure |
| `503 IDENTITY_HISTORY_ALARM`, alert `PlayersIdentityHistoryDiffers` | the security history of S02 differs from the witnessed one | declare the recovery of S02 (higher epoch), or clear a false alarm with a statement of both authority keys |
| `503 AUTHORITY_UNAVAILABLE` | S02 did not confirm the requester | check S02 and its credential |
| `503 PROFILE_UNAVAILABLE` | the key of a private field is not configured | configure the key of that version |
| `409 IDEMPOTENCY_CONFLICT` on a repeated profile change | the profile key version changed between the two | send it with a new key |
| eligibility never `PERMITTED` | S04, S05 and S18 do not exist | expected in C4 |
| alert `PlayersProtectiveRequestWaiting` | a player asked for protection and no case was opened | staff with `players:case.open` open the case |
| `500 UNKNOWN` | the outcome is not known | repeat with the same idempotency key |

The answer of a completed command is stored with it, so a repeat after a lost response is safe.
