# Full validations deferred on this branch

Under the owner decision of 2026-12-26 ([scope](../scope.md)). "Full gate" is the pre-commit local quality gate,
"image gate" is `scripts/check-images.sh`. A commit not listed here as deferred passed the full gate when committed.
Everything listed is covered again only by the final run of both gates on the final HEAD.

| Commit | Run instead | Deferred |
|---|---|---|
| K02 (Kafka image lock, scan, bounds) | gate lint steps, focused catalog and architecture tests, image gate (before a last lint-only change of the Kafka Dockerfile; that image rebuilt and its drift check repeated) | full gate |
| K07 (market catalog relay, offer invalidation) | gate lint steps, focused catalog and architecture tests | full gate, image gate |
| K08 (S12 relay, offer superseded by a newer price) | gate lint steps, focused catalog and architecture tests | full gate, image gate |
| K09 (owner invalidations: model, feed, policy) | gate lint steps, focused catalog and architecture tests | full gate, image gate |
| K09 (trading suspension) | gate lint steps, focused catalog and architecture tests | full gate, image gate |

Image gate passed at `c0fb7c1` (2026-12-26): covers the rows above up to that commit for the image gate only.
| K10 (broker logins, access lists, network) | gate lint steps, focused catalog and architecture tests, facts access script | full gate, image gate |
| K11 (facts drill, alerts, runbook) | gate lint steps, focused catalog and architecture tests, facts access script and drill | full gate, image gate |

Image gate passed at `0b895e5` (2026-12-26), with the broker access check and the facts drill: covers the rows above for the image gate only.
| K11 (S10 legacy cutover test, redelivery and view restore drills) | focused catalog and architecture tests, facts drill | full gate, image gate |
| K11 (view opens only after catch-up) | focused catalog and architecture tests, facts drill (before the operator-rebuild fix) | full gate, image gate |

Image gate passed at `4ba5f23` (2026-12-26), with the broker access check and the facts drill: covers the rows above for the image gate only.
| T503 (main profile only in the player view) | focused catalog and architecture tests; independent review with the rest of C5 | full gate, image gate |
| T502 (event card and name cache) | focused catalog and architecture tests, real images with the facts drill | full gate, image gate |
| T502 (card cache review fixes) | focused catalog and architecture tests, alert rules check | full gate, image gate |
| T502/T503 (event list, detail, filters, cursor) | focused catalog and architecture tests | full gate, image gate |
| T502 (navigation, competitions, seasons, start bounds) | focused catalog and architecture tests | full gate, image gate |
| T502 (start bounds, navigation cut-off warning) | focused catalog and architecture tests | full gate, image gate |
| T503 (market list paging) | focused catalog and architecture tests | full gate, image gate |
| T506 (replay log) | focused catalog and architecture tests; independent review requested | full gate, image gate |
| T506 (stream cursor and endpoint) | focused catalog and architecture tests; independent review requested | full gate, image gate |
| T305 slice 1 (final publication refusals, publications:write) | focused catalog and architecture tests; independent review requested | full gate, image gate |
| T305 slice 2 (instruction publication) | focused catalog and architecture tests; independent review requested | full gate, image gate, sandbox drill |
| T305 slice 3 (resume worker, alert) | focused catalog and architecture tests; alert rules checked; independent review requested | full gate, image gate, sandbox drill |
| T304 main-line move | focused catalog and architecture tests; independent review requested | full gate, image gate, sandbox drill |
| T504 API gateway, stateless parent | focused catalog and architecture tests, gateway tests, single image built and run | full gate, image gate, sandbox drill |
| T504 gateway limits (review B1, B2); T505 S35 sessions | focused catalog, architecture and gateway tests | full gate, image gate, sandbox drill |
| T505 WebSocket gateway; session review follow-ups | focused checks, gateway tests, single image built and probed | full gate, image gate, sandbox drill |

Checkpoint 2026-12-27, commit `fd11874`: `scripts/check-local.sh` passed (financial kernel, recovery drills, catalog
and architecture tests) and `scripts/check-images.sh` passed (images, sandbox smoke including both gateways, Kafka
drills, restores, scan with no fixable HIGH or CRITICAL finding, SBOMs). The rows above are covered up to that commit.
It is not the final evidence of Spec 011: both gates run again on the final HEAD.
