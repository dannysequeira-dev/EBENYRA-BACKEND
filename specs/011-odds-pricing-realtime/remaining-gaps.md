# Spec 011 remaining gaps

From a read-only audit on 2026-12-27 of the open tasks and acceptance criteria against code and tests. An item is
confirmed again when it is worked; none is a claim that something was run.

## Functionality not built

| Item | Gap | Tasks, criteria |
|---|---|---|
| Provider WebSocket pull | Only REST push and SSE pull exist. | T301, T302, T306, A06 |
| Staff odds ticker | No channel; no ticker history. | T502, T505, A11 |
| Market groups | The view stores line and main market; typed MAIN, DERIVATIVES and prop groups are not served. | T502, T503 |
| Main and alternate line profiles | No profile registry or assignment. Whether derivative families replace it is an owner decision. | T304, A05 |
| Game and player prop pricing | Only the manual partition; no prop is priced in any test. | T205, A03, A07 |
| Partner configuration routes | Only the odds feed is routed for partners. | T504 |
| S08 interface files and limits | No OpenAPI, schema or samples; no general rate limit, mapping retirement or idle-feed health. | T301 |
| Fact contracts | None for S08, S11, S12 and S13. | T105, K08 |
| Relay scan | The relay reads all history and `relayEach` pages by sequence, against ADR-028. | T103, K01 |
| Owner epoch | S14 facts and snapshot state none, so a generation across a restore is unproven. | T501, K03 |
| Receipts and history | Policy command receipts, refusals before validation, S13 history by event, profile and time. | T206, T303 |

## Proof missing

- Outbox failure rollback for S08, S11, S12, S13 and S14 (A12).
- Concurrency: opposite-order pricing, version races (T206, T207, A04).
- Spread and counterpart allocation over HTTP (T204).
- Restore and new-write proof for the pricing, model, feed and trading databases (T602, A13).
- Realtime: partner and trader as separate clients, reconnect, restart, slow consumer, off-board lock (T507, A14).
- Family cancellation, disable-withdraws and family membership in realtime frames (A19, A20, A22).
- Facts: commands in flight against market and price facts, reconciliation, truncation (K04 to K08).
- No alert has been seen to fire (K11).

## Closing work

Reviews of C2, C4 and C5 (T405, T508), traceability matrix with actual results (T603), status and documents (T604),
full gate and image gate on the same final HEAD (T605, T606).
