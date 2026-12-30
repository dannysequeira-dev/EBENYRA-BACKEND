# C0 rechecks of the corrected design

2026-12-30. Read-only agents of this repository; documents and code read, nothing run. Not an approval of a gate.

## First recheck

Security: NOT READY, 4 high and 6 medium. Operator: NOT READY, 5 high and 3 medium.

| Finding | Subject | Resolution in design-closure.md |
| --- | --- | --- |
| Sec H1, Op H1 | Fence ignored tenant, operator and lifecycle state | F012-02 usable state raises every affected version |
| Sec H2 | Freshness could be fabricated by restart or push | F012-02 only pulls of this process confirm |
| Sec M3, Op H2 | Restore of S01 left fence and directory without a way | (epoch, version); digests at cursor and watermark |
| Op H3 | S13 handling of a fence refusal undefined | Two answers, no attempt counted |
| Sec M2, Op M1 | States reported too early; offers stay live | 13 s and 17 s; live offers reported |
| Sec M5, Op H4 | Reopening bypassed protection | F012-03 reopening rule, class of automatic restriction, mark after hold |
| Sec H3, Op H5 | Permanent administrators without the tenant statement | D012-14 rule and administration mark |
| Sec H4, Op M2 | Tenant recovery key without lifecycle | D012-14 key life |
| Sec M1 | Query collision; routes without idempotency key | F012-01 length prefixes and key sources |
| Sec M4 | Page age, clock steps, restore bound | F012-06, F012-07 |
| Sec M6 | Session identifier linked tenants; lost actor references | F012-08 session references, UNKNOWN |
| Op M3 | Tasks and matrix did not follow | tasks T112, T311, T511; matrix rows corrected |

## Second recheck

Security: NOT READY with five narrower points, H1, H2, M2, M3, M5 and M6 resolved.

| Finding | Subject | Resolution |
| --- | --- | --- |
| R1 | Unlock, enable and custom roles avoided the tenant statement | Rule over any administrative grant and every act that revives it |
| R2 | Recovery key and mark lost by a restore of S02 | Copy at S01, imported in closed mode |
| R3 | Marked tenant without a registered key | Key required before the mark |
| R4 | Clock anchor unspecified | Midpoint anchor |
| R5 | Derived keys named missing fields | Hashed derivation over existing fields |
| Low | 10 s lead without margin | 15 s |

The architecture review (D1 to D8) is applied in design-closure.md.

## Third recheck

Security, on the corrected sections only: **READY for implementation** in the sandbox and synthetic scope. Two low
clarifications (full recovery key kept at S01; repeats on derived-key routes) were applied afterwards and not reread.

The operator and architecture reviewers did not reread the corrected text. Their findings are checked again in the code
reviews of the checkpoints that build them.
