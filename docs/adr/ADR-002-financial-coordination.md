# ADR-002 — Wallet, Ledger and Transactions coordination

- Status: accepted for the **synthetic sandbox** (money scope only). Wager, Exposure and RG
  coordination remains open. Gate G3 is not passed.
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: S24, S25, S28, later S17, S19, S26, S29, S30

## Context

Wallet and Ledger own separate databases. Source 02 §8.3 proposes a shared initial write boundary
while source 03 §4.2 requires separate databases; the owner's separate-database target applies.
No distributed ACID is available or claimed.

## Options

1. Journal every hold in the Ledger: rejected, doubles hot-path calls and needs a compensating
   journal per cancel.
2. Wallet-only holds with Transactions orchestration: **chosen**. A hold is not a permanent
   movement.
3. Wallet as commit decision point: rejected, a permanent Wallet change must reference a journal.

## Decision

- S25 is the only orchestrator. Wallet and Ledger apply idempotent effects and accept mutating
  commands only from the Transactions workload credential. No database transaction spans a remote
  call.
- **Commit decision point:** one local transaction in `db_transactions` that inserts the operation
  and conditionally moves the reservation out of `RESERVED`. A partial unique index allows a single
  live terminal operation per reservation. Before it commits nothing happened; after it commits the
  operation only rolls forward.
- **Persisted steps:**

| Operation | Steps |
|---|---|
| Reserve | `WALLET_HOLD` |
| Deposit | `WALLET_VERIFY` → `LEDGER_POST` → `WALLET_CREDIT` |
| Finalize win, loss, payout | `LEDGER_POST` → `WALLET_CAPTURE` |
| Cancel | `WALLET_RELEASE` |
| Reversal, net debit | `WALLET_HOLD` → `LEDGER_REVERSE` → `WALLET_CAPTURE` |
| Reversal, net credit | `LEDGER_REVERSE` → `WALLET_CREDIT` |
| Reversal, net zero | `LEDGER_REVERSE` |

- **Unknown outcomes:** a timeout, connection failure or server error leaves the operation
  `PENDING`. A recovery worker re-sends the same command with the same command key. Downstream
  services return the recorded result for the same key and payload, and a conflict for a different
  payload. Unknown is never reported as success and never releases a hold.
- **Rejection** is only possible while no durable effect exists: a denied or impossible hold, or a
  deposit to a wallet that does not exist in scope.
- **Blocked:** a payload conflict or a permanent downstream refusal after a possible effect sets
  `recovery_blocked`. Retries stop, a metric is raised and the operation stays `PENDING` for manual
  resolution. There is no operator command to edit balances.
- **Fencing:** each attempt holds a lease with a monotonically increasing epoch; every state write
  is conditional on it. A stale worker can only replay identical idempotent effects. Each Wallet
  hold accepts exactly one terminal command, identified by its operation.

## Rules added after independent review

- An accepted command is replayed before limits, validation of changeable policy or the guard can
  answer differently. A guard denial re-checks for an accepted duplicate. A retry that arrives
  before the original commits can still be denied; clients resolve by lookup with the same key.
  The shipped guard cannot trigger this. **The real guard client (S04, S05) must not ship before
  the intent or the guard decision is persisted per key.**
- A hold is a refusal only on proof: a recorded `DENIED` receipt, the Wallet's own `NOT_FOUND`, or
  `CURRENCY_MISMATCH`. Wallet receipts are looked up first. **Receipt purging (ADR-011) would break
  this proof and must revisit it.**
- The Ledger allows one journal per operation and the Wallet one movement of each kind per
  operation, independently of command keys.
- Databases enforce the saga step graph, the reservation graph, rejection only before an effect,
  sticky blocking, balances explained by movements, write-once receipts, and journal validation on
  every inserted line.
- Every workload credential is bound to explicit tenant/book scopes. Only the Transactions
  credential at Wallet and Ledger has all scopes; it acts on persisted, already authorized intents.
- A win above the technical maximum is refused and the reservation stays held until ADR-005 defines
  payout caps.

## Reconciliation and freeze

S29 relies on one ordering fact: a Wallet movement is written only after its journal commits. A
confirmed discrepancy freezes the wallet against new holds. Captures, releases and ledger-confirmed
credits still apply, so existing obligations settle. The freeze is irreversible **until a governed
resolution workflow exists (S32)**; it is not intended as permanent policy. A holder of the freeze
credential can freeze any wallet; Wallet cannot verify the cited run. Thresholds for alerting and
blocking remain open (ADR-010).

## Amendment of 2026-11-29: hardening

This section supersedes the statements above and below about an irreversible freeze, sticky
blocking, the missing reservation expiry and the unpersisted guard decision.

- **One verdict per key.** S25 persists one verdict per idempotency key of a deposit or
  reservation. An acceptance commits together with its operation; a final denial commits alone; the
  unique key makes them exclusive. A retryable failure is not a verdict. An acceptance is never used
  to skip a protection check. This closes the retry window described under the rules above.
- **Freeze release.** One credential requests and another approves. The request is bound to the
  freeze sequence, so a later freeze voids it. The database refuses an unfreeze without an approval
  made in the same transaction. A release changes no balance.
- **Resume of a blocked operation.** The only resolution is to send the same idempotent command
  again, with the same two-principal rule. The request is bound to the lease epoch, and resuming
  advances the epoch. Nothing can force an outcome.
- **No shipped grant.** No shipped credential holds a release or resume permission, because staff
  identity (S02) and audit (S32) do not exist.
- **Reservation expiry** exists for the casino product only and is off unless a time-to-live is
  configured, which no decision approves yet (ADR-010). It competes at the commit decision point.
  A cashier withdrawal can never expire.

## Deviations from the architect proposal

- No abort tombstone and no reservation expiry. Re-sending the idempotent hold yields a definitive
  answer; expiry needs a time-to-live that is not approved (ADR-010).
- A net-debit reversal first holds the funds. If they were spent or withdrawn, the reversal is
  rejected with no journal effect. This keeps Wallet and Ledger aligned while ADR-007 is open.
- No separate numeric fence in Wallet; the single-terminal-command rule covers it.

## Consequences and risks

- Between `LEDGER_POST` and the Wallet step, Wallet and Ledger legitimately differ. Reconciliation
  must treat the operation as in flight.
- The Wallet trusts the `journalId` supplied by Transactions; it does not call the Ledger. S29 must
  match movements to journal lines.
- A blocked operation needs a governed resolution workflow that does not exist yet.
- No automatic expiry means an abandoned reservation stays held until its owner cancels it.

## Rollback

Stop accepting new intents, keep status lookup, let the recovery worker drain, reconcile. Schema
changes are forward-only. Journals and movements are never deleted.

## Disabled until decided (fail closed)

Resettlement after withdrawal (ADR-007), fees, FX, bonus buckets, partial loss, multiple or partial
finalization, replacement after reversal, reservation expiry, deposit chargeback, real payment
providers, sportsbook capture-at-acceptance accounts, idempotency record purging (ADR-011).
