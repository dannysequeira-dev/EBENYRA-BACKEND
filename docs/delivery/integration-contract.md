# Cross-repository integration contract v0 (proposed)
Companion frontend: https://github.com/dannysequeira-dev/EBENYRA-FRONTEND. Semantic operation names below are not implemented endpoints; backend publishes approved OpenAPI and event schemas before clients integrate.

| Capability | Owner | Request/response minimum |
|---|---|---|
| Resolve context/session | S01/S02 | tenant, book, brand, actor audience, allowed scopes, policy version; no browser-supplied authority |
| Read protection | S03–S05 | own-account status and allowed action; minimize personal data; unavailable mandatory guard denies |
| Browse | S35 with S06/07/10/14 | event/market/selection IDs, line/price version, state, cursor, asOf, freshness |
| Quote | S16 | selection IDs/version, stake/currency, product; quote ID, expiry, authoritative terms/rule version, rejection reason |
| Submit / lookup wager | S17 | stable idempotency key and hash, quote ID, explicit consent; operation ID, status, accepted immutable ticket reference if accepted |
| Wallet / cash intent | S24/S26 | own-account spendability and asOf; amount/currency, stable intent, authoritative operation status |
| Staff market command | S13/S14 | scope, expected version, reason, maker/checker when required; audit reference and result |
| Results/settlement | S09/S22 | authorized version, provenance, approval, result reference; never client payout instruction |
| Operations | S31–S33 | scoped audit/incident/reconciliation views, cursor; no unfiltered ledger or PII |

Contract rules: opaque IDs, UTC ISO timestamps, decimal strings for odds and money or explicit minor units (ADR-006), correlation ID, schema version, explicit state and freshness. Errors include machine code, safe message, correlation, retryability; distinguish denied, conflict, suspended, unavailable, requote, pending and unknown. Never expose internal exception or secrets. Same key + same payload returns same operation; altered payload conflicts. Lookup after ambiguous outcome; no new key for retry. Snapshot + cursor stream: dedupe, ordered per scope, detect gap, resnapshot, bounded reconnect. Backward-compatible additions, consumer tests, schema drift gate and supported-version rollback. Access checks per command/query. No contracts exposed to frontend as production-ready until approved and verified.
