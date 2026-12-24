# RB-7 — inventory, reviews and proposed repair

State at base `e84cb3a`: **open**. Every finding below is static reading; no test or database run proves it.

## Requirement

ADR-024 D3 and `docs/delivery/release-blockers.md` RB-7: before the first real publisher or consumer, deterministic event
identity, uniqueness on `(aggregate_id, event_type, aggregate_version)` and a deduplicating inbox in every consumer. The
wording is not limited to one producer; `contracts/events-and-recovery.md` states that a sports-only publisher is not
allowed either.

## Inventory

`V1` is the first migration of the service. No later migration adds uniqueness to the four financial outboxes.

| Producer | Path | Identity | Natural-key uniqueness | Gap |
| --- | --- | --- | --- | --- |
| Shared financial writer | `infrastructure/outbox/java/.../Outbox.java` | `UUID.randomUUID()` | none of its own | Identity |
| Wallet | `wallet-container/.../db/wallet/V1__wallet.sql` | random | none (`event_id` key only) | Identity, uniqueness |
| Ledger | `ledger-container/.../db/ledger/V1__ledger.sql` | random | none | Identity, uniqueness |
| Transactions | `transactions-container/.../db/transactions/V1__transactions.sql` | random | none | Identity, uniqueness |
| Reconciliation | `reconciliation/.../db/reconciliation/V1__reconciliation.sql` | random | none | Identity, uniqueness |
| S06 sports catalog | `JdbcCatalogFacts`, `V1__catalog.sql` | derived | exact tuple | Restore reuse, below |
| S07 event lifecycle | `JdbcLifecycleFacts`, `V1__events.sql` | derived | exact tuple | Restore reuse, below |
| S10 market catalog | `JdbcMarketFacts`, `V1__markets.sql` | derived, with subject | tuple **plus subject** | `SelectionDefined` shares one tuple; archive writes no fact |
| Inbox | none in production code | — | — | Required with the first consumer |

Recovery control has no outbox. The `outbox_event_admitted` triggers check epoch, mode and phase; they do not
deduplicate.

### Financial write paths (D3)

Within one database timeline no path was found that commits two rows with one natural key: saga finish
(`SagaEngine`), unfinished-operation resolution (`UnfinishedOperationResolver`) and resume (`RecoveryServiceImpl`) write
the event in the transaction that wins a compare-and-set; wallet writes follow a version compare-and-set; ledger writes
only when the journal insert wins. That protection is application logic, not the constraint D3 requires.

Across a restore (inference from the code, untested):

- Transactions and Ledger can re-emit a fact under the same key with a new random `event_id`, which defeats inbox
  deduplication by identity.
- A Wallet version can be reached again by a different operation, so the same key can carry different content. A derived
  identifier alone does not solve this; an inbox must compare the payload hash and quarantine a conflict.
- The S06, S07 and S10 identifiers do not cover content, so the same applies to them.
- A `Rejected` before a restore and a `Committed` after it have different keys; uniqueness cannot detect the
  contradiction.

## Independent reviews (T003)

| Reviewer | Scope | Result |
| --- | --- | --- |
| `architect` (Opus), read-only | Package, ADR-015/024/026, gate rules | NO-GO; no publisher or consumer; no compliant location for pure S12 code |
| `security-reviewer` (Opus), read-only | Outbox writers, migrations, triggers, recovery paths | NO-GO; High: financial identity and uniqueness absent; High: tuple alone unsafe across restore; Medium: S10 tuple, archive fact; Low: the DR fingerprint (`scripts/dr/lib.sh`) omits constraints and indexes |

Neither review is a certification.

## Owner decision needed

**Recommended: authorize a scoped financial RB-7 slice with its own spec, review and gates.** It is not authorized here
and nothing of it was applied.

1. `Outbox.append`: derive the identifier with `DerivedId.of("outbox-fact/1", producer, tenant, book, aggregateType,
   aggregateId, eventType, aggregateVersion)`.
2. Forward migrations (wallet V11, ledger V7, transactions V14, reconciliation V13):
   `UNIQUE (aggregate_id, event_type, aggregate_version)`. Stop if duplicates exist; never delete or rewrite rows.
3. Existing rows keep their random identifiers. Keep them out of any relay by a recorded cutover and bootstrap consumers
   from owner snapshots.
4. Recovery: a constraint fires no admission trigger. In resolution, a violation rolls back and is reported `LOST`, which
   fails closed but leaves the pass incomplete until investigated.
5. DR: take a new coordinated set after migrating; older sets restore at the old schema, migrate, pass the duplicate
   check and still satisfy the fence before opening.

Proof required: each financial database refuses a duplicate tuple; identity is stable across instances and restarts;
migration succeeds on populated data and aborts on seeded duplicates; every path above emits once under races and abrupt
termination; back up, restore and resolve gives the same terminal `event_id`; reused versions with other content are
quarantined by the inbox; a `Rejected`/`Committed` contradiction across a restore is detected; old and new coordinated
sets restore, fence, migrate, reopen and accept a new write.

The alternative, amending ADR-024 D3 and RB-7 to apply per enrolled producer, changes the requirement instead of meeting
it, and would still leave the restore-reuse and S10 findings.

## Within this scope

The S10 finding is nonfinancial and authorized by D011-3 (T101). **Done; it does not close RB-7.**

- New `SelectionDefined` facts (schema 2) have their own `MarketSelection` aggregate; `V2__selection_fact_identity.sql`
  makes new facts unique on the natural key and refuses the earlier form. Earlier rows are unchanged, are never to be
  relayed and can no longer be updated. `MarketArchived` is now written.
- Focused run of `MarketCatalogIT`: 24 tests, 0 failures (`.artifacts/spec011/t101-focused-2.log`). The first run had one
  failure, a wrong revision number in the new test (`t101-focused.log`).
- One-off dump and restore of a database holding two earlier rows, on the pinned PostgreSQL image in a container with
  no network: rows kept, constraint still not validated, both refusals in force (`legacy-restore.log`). This is a manual
  check, not a repeated test; `scripts/catalog-smoke.sh` restores only databases that start at `V2`.
- Review by `security-reviewer`, static, of the diff before commit: no High or Medium; three Low (legacy restore
  unproven, stale service README, archive of a draft undocumented). Addressed by the check above and by the README,
  contract and runbook text. These follow-up edits were not re-reviewed; none changes code.
- Not done: the generic inbox (needs a consumer) and facts that later projections may need from S06.

## Broker and topology (T004, design notes only)

No ADR is accepted and no dependency or image was added. For the resumed run: ADR-028 is the next free number; Apache
Kafka in KRaft mode, one broker, private listener only (D011-4); version, digest, client compatibility with Spring Boot
4.1.3, license and image scan must be verified then, not assumed from this note; inbox unique on `(consumer, event_id)`
**and** on `(consumer, producer, aggregate_id, event_type, aggregate_version)` with a stored payload hash.

## Safe resume point

T102, after the owner decides on the financial slice. No publisher, relay, consumer, broker or gateway before RB-7 is
closed with evidence and independent review.
