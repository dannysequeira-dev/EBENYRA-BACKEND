# ADR-006 — Currency, minor units and rounding

- Status: accepted for the **synthetic sandbox**. Payoff rounding rules and real currencies are open.
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: every service that carries an amount

## Options

Signed 64-bit integer minor units, or `NUMERIC`/`BigDecimal` at every layer. Both are exact; the
latter lets scale drift appear at each boundary.

## Decision

- In memory: `Money(CurrencyUnit, long minorUnits)` with overflow-checked arithmetic
  (`libs/money`). In PostgreSQL: `BIGINT` minor units plus `CHAR(3)` currency.
- On the wire: a plain decimal **string** plus currency code. Parsing never rounds; more decimals
  than the currency scale, exponents and other notations are rejected.
- Only the ISO 4217 test code `XTS` is registered, with a synthetic scale of 2. A real currency
  needs an amendment.
- The only rounding operation takes an explicit `RoundingMode`; there is no default.
  Wallet, Ledger and Transactions never multiply or round.
- Every money operation is bounded by a configured maximum. A service without one does not start.
  The sandbox value is synthetic and is **not** an approved limit (ADR-005).
- Binary floating point is banned repository-wide by Checkstyle.

## Open

Payoff rounding mode and stake increments (with ADR-004), conversion and FX, fee rounding.

## Risks and rollback

A currency scale must never change once amounts exist. Rollback of a registry entry is only possible
while no stored amount uses it.

## Path note (2026-12-14, spec 008)

`libs/money` named above is now `common/java/common-domain` (package `com.ebenyra.common.domain.money`). The decision
is unchanged.
