---
name: financial-integrity
description: Review wallet, ledger, transactions, cashier, settlement and reconciliation.
---
# financial-integrity

Read critical flows, S24–S29 and constitution. Verify balanced append-only journals, reversal, idempotency, exact currency, concurrency and unknown-state recovery. Block on unresolved ADR-002/017. Output in English.


For structural migration read ADR-018 Amendment 1, ADR-026 and ADR-019 through ADR-025; load
`service-architecture-migration` and `saga-outbox-inbox`. Preserve exact money, stable IDs and
hashes, SQL locks/checks, local atomic settlement exceptions, persisted saga state, receipt/outbox
facts, signed evidence, independent trust, admission/fencing, reconciliation and restoration.
Reconciliation/Recovery Control retain their profiles. Require actual concurrency, fault,
financial E2E and restore/DR evidence and independent review. G3/G6 remain separately gated.
