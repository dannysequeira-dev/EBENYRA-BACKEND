# Integration facts, RB-7 and recovery

Proposed v1; ADR-015, ADR-024 D3, the release-blocker register, service
contracts and financial admission/recovery invariants take precedence.

## Mandatory precondition, before every real publisher or consumer

Inventory every persisted outbox schema, write path and recovery completion
path including common infrastructure, financial and catalog services. Trace
D3 at the actual code and migrations, event identity, aggregate version,
payload hash, uniqueness enforcement, retry/recovery event creation, prior
facts and every consumer's inbox. Produce a table with path, observed evidence,
gap, risk, allowed change and test. Existing local S07 outbox is not proof of
global RB-7; S10 SelectionDefined records multiple subjects at the same
market revision and type. Explicitly resolve the tuple requirement, e.g.
versioned selection aggregate identity derived from stable market/selection
identity for **new** integration facts, or carefully justified forward-only
additive schema/read model with equivalent named authority and uniqueness.
Do not mutate historic event IDs, hashes or subjects or invent evidence;
never silently drop legacy facts, relabel old financial events, or claim
an equivalence that contradicts ADR-024. Prove safe historical
bootstrapping/cutover, collision resistance, old/new schema compatibility,
no duplicate logical fact and rejected conflicting payload. S06 catalog
changes needed by S35 require authoritative facts or a verified snapshot
handoff; S07 facts are tenant-wide and fan-out only to authorized book
projections. Ensure S10 archive/definition availability invalidates
published offers, not just creates. Add only required nonfinancial
forward migrations under D011-3.

RB-7 is globally worded. If financial outbox identity, D3, uniqueness or
migration remains unresolved, write a concrete separately approvable patch
proposal and STOP before starting any real broker producer/consumer
(including a publisher only for sports). Closure requires independent
architecture/security/recovery review of actual evidence and the exact
scope in release-blockers.md. It is not sufficient to leave financial
topics disabled. No change to financial functions, DDL or recovery code
authorized in this spec, except the items of the owner amendment D011-15 (scope.md). No waiver by claiming sports-only nonfinancial use.
A blocked run may deliver safe local pure computation only if it does not
violate mandatory prerequisite; never mark Spec 011 complete.

## Identity, slots and restore (D011-15)

- New financial facts have `event_id = DerivedId("outbox-fact/1", producer, tenant, book, aggregate type,
  aggregate id, event type, aggregate version)`. Earlier rows keep their random identifiers. A consumer treats the
  identifier as opaque and deduplicates by identifier **and** natural key (`Inbox`).
- A consumer declares, per producer that it accepts, which facts exclude each other at one version:

| Producer | Declaration |
|---|---|
| `wallet` | one fact per version, any type |
| `ledger` | per type; a journal states one fact, so `JournalPosted` and `JournalReversed` share a slot |
| `transactions` | per type; `MoneyOperationCommitted` and `MoneyOperationRejected` share a slot |
| `reconciliation` | per type; the three run outcomes share a slot |
| S06, S07, S10 | per type; each publishes its exclusive types with its wire schema (T105) |

- Transactions versions are not monotonic: terminal facts are version 1 and `MoneyOperationRecoveryResumed` is the
  blocked epoch plus 1. A consumer must not drop a fact only because its version is lower.
- The inbox alone is not restore protection: a restored owner can reach a version again with another type or
  content. After an owner restore a consumer starts a new generation of its projection from the owner's snapshot.
- A consumer parses a payload so that decimals stay exact (`BigDecimal`, or strings); the inbox refuses a binary
  floating point number.
- No financial outbox is enrolled in a relay here. Enrolling one needs a recorded cutover and a snapshot bootstrap,
  because of the earlier random identifiers.

## Messaging after verified RB-7 closure

Use approved scoped broker decision and transactional outbox mechanism,
one publisher per owning service or equivalent explicit ownership.
No financial topic enrollment or publisher for financial outboxes in this
slice, even after prerequisite is satisfied. Only necessary nonfinancial
events. Private internal broker listener, bounded durable queues, retention/
partitions and ACL/network separation as feasible in sandbox, no public
broker or DB. Pin version/digest in ADR and Docker; specify local failure
budget, client deadlines and retry limits, use bounded retry/backoff/DLQ
with observable poison state, do not drop live invalidation. Use existing
approved platform primitives or additive generic infrastructure; no shared
model/business logic or financial regression.

Envelope fields: deterministic event_id, producer, event_type,
schema_version, aggregate_type/id/version, tenant_id, book/profile scope
where owned, UTC occurred_at/recorded_at, correlation_id/causation_id,
idempotency_key, trace_id, actor (internal/redacted as appropriate), exact
payload and hash. Match existing encoding/hash contracts where compatible.
DB unique event ID and ADR-required tuple, immutable fact wrote atomically
with owner state and receipt; multiple fact types may share aggregate
revision, different same-type subjects must have legitimate distinct
aggregate identity. Preserve actual original source revision. Partition by
stable scoped aggregate identity for order, explicit dependency revisions/
generation for cross-aggregate consistency; no global broker ordering claim.
Separate durable relay status from immutable fact. Ack broker send before
mark delivered, crash-window duplicates expected. Do not swallow failing
writes, reorder stale facts into newer state, publish uncommitted changes or
assume broker transaction equals DB transaction.

Consumers use private transactional inbox unique (consumer, event_id)
(or equivalent), check hash and schema, and atomically commit local state,
inbox receipt and outgoing facts/cursor/replay log. Ack/advance offset after
DB commit; repeat same event harmless before/after crash. Conflict same
identity different hash is poison, quarantine with bounded evidence and
fail closed dependency. Stale aggregate version cannot overwrite; gaps
detected, obtain authoritative bounded version/snapshot and reconcile or
halt affected scope, not skip. No import of owner DTO/entity code; versioned
wire contract, contract fixtures and compatibility tests. Explicit tests for
outbox rollback, crash after broker ack, crash after inbox commit/before
offset, reordered messages, duplicate and poison. Document dispatch topology,
topics, event schema/partition keys, producers/consumers and replay policy.

Minimum fact inventory (exact names may align with existing service cards):
- S06/S07/S10 catalog and lifecycle/definition/archive facts needed for
  pinned-read authority, current lifecycle and projection rebuild.
- S08 OddsProposalReceived/Accepted, FeedDegraded/Recovered; state and
  freshness facts, no credential or raw confidential data.
- S11 ModelVersionApproved/Retired.
- S12 PriceVersionPublished (calculated price only, distinguish from S14),
  PricingRejected, DerivedMarketsRepriced / coherent generation ready.
- S13 TradingInstructionCreated/status evidence, LineProfileChanged,
  MainLineChanged, TradingSuspensionRequested, follow/lock change.
- S14 MainLineAssigned (as built: the main line of a family for a profile, with its pointer revision and the markets
  known to be of the family), EventBoardChanged, offer opened/suspended/resumed/closed and
  MarketVersionPublished / generation committed, with complete snapshot
  or authoritative reference + version.
- S35 scoped read projection update/replay stream and lag indicators.
  Only sanitized scoped projection data leaves WS gateway.

Use synchronous authoritative reads with explicit deadline/identity
instead of foreign SQL; event-driven notification not proof of latest
owner state. Avoid event loops, signaled stale state and repeated retries
that reopen from older messages. S14 recalculates effective state on relevant
facts and idle expiry; S35 preserves latest versions and stale locks.
No money events consumed or emitted.

## Restore and rebuild

Backup/restore each new private database independently with schema/data/
history/inbox/outbox and owner/app grants verified; compare data and prove
a subsequent authorized **new write** and event projection (not repeat
old receipt). For gateways no database; restart with authenticated resume.
Test broker restart/delivery replay, loss of relay mark, consumer restart and
DB restore with broker offsets ahead/behind DB. Offset is not authority
for restored DB; stop/mark stale, reconcile authoritative owner snapshots,
cutover watermarks and durable replay/inbox under new projection generation.
Never reuse pre-restore cursors as current generation. Snapshot source must
cover full authorized scope, bounded pages, consistent version/watermarks;
capture committed changes around snapshot, apply idempotently with version
guards, validate caught up, then atomically activate generation. No lost
OFF_BOARD/terminal invalidations. If restore status/authority cannot be
proven, refuse fresh public offers and require explicit operator
revalidation. Before broker/owner restart and restore, demonstrate stale
locks, replay or resnapshot, no old price or board state automatically
reopens. Document operator steps, health/lag/freshness metrics, quarantine
recovery and cleanup, bounded retention/disaster assumptions. Preserve
existing coordinated financial DR set/drill, recovery control plane
fences and financial restores without broadening it. New catalog/pricing DB
restore tests independent of financial coordinated recovery, not G3/G6.
