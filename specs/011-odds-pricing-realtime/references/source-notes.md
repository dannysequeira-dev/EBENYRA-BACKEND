# Source traceability for Spec 011

The project source register and approved ADRs remain authoritative.
Owner-approved scoped requirements are not a license to infer house rules.
The following notes summarize relevant passages of source 01, Danny
Sequeira's *Sportsbook de Principio a Fin: Mercados, Odds, Límites y
Liquidación*, inspected in the owner's supplied library copy (177 pages).
The source is conceptual and broader than this implementation slice.

| Source section / PDF pages | Relevant principle | Spec implementation |
| --- | --- | --- |
| Ch. 5, pp. 23–29 | Derivatives derive from shared base distribution; conditional DNB, alternate totals/spreads, sports/period and prop models need explicit suitable coverage. Model coherence differs from predictive accuracy. | MOD-01–03/PX-04. Finite exact synthetic distribution and explicit evaluators; unsupported families refused, no SGP/correlation or observed result. |
| Ch. 16, pp. 112–117 | Line points and odds/juice are distinct; mathematical, commercial and operational changes require coherent counterpart calculations, ladder and rounding, versioned audit. | PX-01–03/TD-01–03. Distinct market identity for moving points; price change versioned and validated. |
| Ch. 16, pp. 128–135 | Synchronization across opposite lines, totals, three-way, push-aware bets and derivatives; commercial decisions distinct from mandatory mathematical constraints. | PX-02–05/TD-04. Full batch, supported families and versioned limits; explicit strategy and stale-dependent suspension. |

Exact formulas, synthetic policies and bounded strategy selection are
normative in contracts/pricing.md. Independent risk-reviewer must check
the derivations, weighted payout and post-rounding margin. No profit/
arb-free claim beyond explicitly supported complete partition invariant.
Ch. 4 and 5 are conceptual grounds in the source register; verify any
additional section from actual supplied source or repository excerpts
before relying on it. If unavailable, use the explicit synthetic
contract only; don't guess production rules, fabricate citations or
treat illustrative odds, times, limits, model assumptions as approved
house policies.

Existing repository service and domain cards, ADR-013/014/015/018/026/027,
ADR-024 D3, Spec 010 S07/S10 contracts, gateway-realtime.md and
release-blockers.md are the technical source of truth. Scope D011-1–14
adds the owner-authorized development slice, not a general expansion.
