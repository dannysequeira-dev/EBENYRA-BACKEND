# Spec 011 remaining gaps

From a read-only audit on 2026-12-27 of the open tasks and acceptance criteria against code and tests. An item is
confirmed again when it is worked; none is a claim that something was run.

## Functionality not built

| Item | Gap | Tasks, criteria |
|---|---|---|
| Market filters | Groups are served from configuration (empty by default); family and participant filters, specifier-keyed groups and group narrowing of the channel are not built. | T502, T503 |
| Player prop pricing | A game proposition is priced by hand and published; no player prop is, and no model covers any prop. | T205, A07 |
| Partner configuration routes | Only the odds feed is routed for partners. | T504 |
| S08 interface files and limits | No OpenAPI, schema or samples; no general rate limit, mapping retirement or idle-feed health. | T301 |
| Fact contracts | None for S08, S11, S12 and S13. | T105, K08 |
| Relay scan | The broker relay of S07, S10, S12 and S14 still searches the whole outbox history. A trigger-filled pending table would bound it and needs one sentence of ADR-028 changed, which the owner decides. It matters before enabling the broker. | T103, K01 |
| Restore with the broker on | No S14 restore has been drilled with the broker on. An unnoticed restore is bounded by board authority, not detected; an owner epoch would not change that. | T501, K03 |
| Receipts and history | Policy command receipts, refusals before validation, S13 history by event, profile and time. | T206, T303 |

## Proof missing

- Concurrency: opposite-order pricing, version races (T206, T207, A04).
- Spread and counterpart allocation over HTTP (T204).
- Realtime: partner and trader as separate clients, reconnect, restart, slow consumer, off-board lock (T507, A14).
- Family membership in realtime frames (A22).
- Facts: commands in flight against market and price facts, reconciliation, truncation (K04 to K08).
- No alert has been seen to fire (K11).
- Staff ticker (`contracts/staff-ticker.md`): a late-committing transition, a feed overlap above 200 rows, two S35
  instances at once, loss of `trading:ticker` on an open socket, and S35 failure through a real gateway are not tested.
  The ticker has no metric or alert of its own.
- Profile registry: retiring a profile does not withdraw what it has published; an instruction in flight can finish.

## Closing work

Reviews of C2, C4 and C5 (T405, T508), traceability matrix with actual results (T603), status and documents (T604),
full gate and image gate on the same final HEAD (T605, T606).
