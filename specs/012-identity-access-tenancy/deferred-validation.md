# Spec 012 — Validation that has not been done

This is a documentation package. The list says what nobody may assume from it.

## Not run on these documents

| Check | Why | When |
| --- | --- | --- |
| `scripts/check-local.sh` and `scripts/check-images.sh` | Nothing to build, and Docker commands were not permitted in this session | Before any commit, as the repository requires |
| Markdown lint | The same | With the local gate |
| Rendering of the Mermaid diagrams | No renderer was available | T001 |
| Validation of the JSON Schema by a validator | The same | T103, with vectors |
| Secret scan of the new files | The same | With the local gate |

What was checked by reading is in [evidence/reviews.md](evidence/reviews.md).

## Not proven by the design

| Statement | Would be proven by |
| --- | --- |
| Library parts work without Spring Security's filter chain | T201 |
| `btree_gist` can be used with the approved image and roles | T104 |
| ES256 needs no further library, and Ed25519 would | T004 |
| Limits: 12 s | A-STF-07 |
| Limits: 32 s and 37 s | A-STF-23 |
| Limits: 17 s and 15 s | A-ORG-05 |
| Limits: 10 s automatic; 10 s realtime | A-STF-12; A-RT-06, A-RT-07 |
| Limits: 60 s and 10 min for a signing key; 37 s (changes) and 57 s (reads) after an undeclared restore | A-MCH-09; A-REC-07 |
| Clocks differ by at most 2 s | Not provable by a test. Watched by an alert (A-OPS-05) |
| `infrastructure/platform` needs no change for the edge hook | T501 |
| Hash cost and memory of S02 | A-AUT-15 |
| One S02 carries the load of a sandbox | T508 |
| A race has only the stated results | A-STF-07, 08, 09, A-AUT-13 |
| A restore revives nothing | A-REC |
| No financial behaviour changed | A-REG-06, 07 |

## Needs the outside world

Real Google clients, real DNS, a mail provider, real devices with passkeys, browsers with TLS and `__Host-` cookies, legal advice, a penetration test, load and long runs,
redundancy and production keys. None is part of a local gate, and none may be reported as done because a synthetic counterpart passed.
