# Spec 011 remaining gaps

From a read-only audit on 2026-12-27 of the open tasks and acceptance criteria against code and tests. An item is
confirmed again when it is worked; none is a claim that something was run.

## Functionality not built

| Item | Gap | Tasks, criteria |
|---|---|---|
| Market filters | Groups are served from configuration (empty by default); family and participant filters, specifier-keyed groups and group narrowing of the channel are not built. | T502, T503 |
| Mapping over the public gateway | Partners have only the odds routes; feed mappings are registered on the internal API. No contract row names a public mapping route. | T504 |
| Single-market price read | `GET /v1/markets/{id}/prices` of the read contract is not built; a player reads the prices of an event. To be accepted by the owner. | T502 |
| Freshness field | Reads and frames state `validUntil` and, for lists, `asOf`; there is no `freshness` state. To be accepted by the owner. | READ-02 |
| Unnoticed restore | A publication database restored without the runbook's rebuild is bounded by board authority, not detected. To be accepted by the owner before enabling the broker. | T501, K03 |
| Receipts and history | Policy command receipts are not built. A command refused before it is recorded leaves no history. To be accepted by the owner. | T206, T303 |
| Degradation scope | `FEED_DEGRADED` covers the reference prices of the whole book, wider than the dependent scope of the trading contract. It fails closed. To be accepted by the owner. | A06 |
| Partner limit answer | The 429 has no problem body and the gateway drops `Retry-After`. | T504 |

## Proof missing

- Live price reads are made per connection, not shared per book: a change of a watched event costs one read for each
  watcher, through 8 places. Overload tells clients `STALE`; it is not measured.
- Concurrency: opposite-order pricing and its version race are tested; publication and instruction races are not (T207, A04).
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
