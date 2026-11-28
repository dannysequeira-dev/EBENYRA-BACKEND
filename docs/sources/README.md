# Source authority and traceability

English titles below are translations of the supplied Spanish source titles. These documents are external attachments; the repository contains English design summaries, not the original PDFs or a complete translation.

| Source | Version/date | Scope |
|---|---|---|
| 01 — Sportsbook from Start to Finish: Markets, Odds, Limits and Settlement | 13 November 2026, 177 pages | Functional and mathematical reference cited by 02/03; Located in owner file library; not yet supplied to repository or fully reviewed |
| 02 — EBENYRA Core Sportsbook Domain Blueprint | v0.2, 18 November 2026, 40 pages | Domain ownership, rules and invariants, D01–D35 |
| 03 — EBENYRA Backend Architecture and Microservices | v0.1, 18 November 2026, 35 pages | Service topology, protocols and ownership, S01–S35 |

Constitution governs engineering; approved ADRs resolve design decisions. Source 02 governs business semantics; source 03 governs physical service boundaries. Source 02 §8.3 proposes a shared initial Wallet/Ledger write consistency boundary; source 03 §4.2 requires separate private databases. Honor the owner's separate-DB target; resolve exact recovery and compensation in ADR-002 before implementation. Do not silently erase this conflict. Source 01 was located in the owner file library (Sportsbook de Principio a Fin Mercados, Odds, Límites y Liquidación(7).pdf, 177 pages, dated November 13, 2026). Make the original available locally under authorized access and review applicable chapters before relying on detailed product rules. No supplemental example is an approved house rule.
