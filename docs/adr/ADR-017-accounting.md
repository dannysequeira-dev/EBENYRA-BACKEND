# ADR-017 — Synthetic chart of accounts and journals

- Status: accepted for the **synthetic sandbox only**. This is not an approved accounting policy;
  independent finance review (gate G3) is required.
- Date: 2026-11-28
- Owner: Danny Sequeira
- Affects: S25, S28, S29

## Accounts

Scoped per tenant, book and currency.

| Account | Type | Reference |
|---|---|---|
| `SYNTHETIC_FUNDING_CLEARING` | asset | none |
| `PLAYER_CASH_LIABILITY` | liability | wallet id |
| `GAMING_STAKES` | revenue | product |
| `GAMING_PAYOUTS` | expense | product |

No fee, bonus, FX, debt or pending-wager account exists.

## Journals

Example: 1000 available, reserve 100. `P` is `PLAYER_CASH_LIABILITY`.

| Event | Journal (debit / credit) | Wallet effect |
|---|---|---|
| Deposit 1000 | Dr clearing 1000 / Cr P 1000 | credit 1000 |
| Reserve 100 | none | hold 100 |
| Cancel, confirmed withdrawal failure | none | release 100 |
| Withdrawal paid | Dr P 100 / Cr clearing 100 | capture 100 |
| Win, gross return 250 | Dr P 100 / Cr stakes 100; Dr payouts 250 / Cr P 250 | capture 100, credit 250 |
| Full loss | Dr P 100 / Cr stakes 100 | capture 100 |
| Reversal | every line of the original with the opposite side, linked by `reversal_of` | net opposite movement |

`grossReturn` includes the returned stake. Each journal has at least two lines, balances exactly,
is append-only and can be reversed at most once. A reversal cannot itself be reversed.

## Reconciliation invariant

For every wallet, the `PLAYER_CASH_LIABILITY` position equals `available + held`, except while an
operation is in flight between its Ledger and Wallet steps.

## Risks and rollback

Revenue recognition at finalization is a sandbox simplification. Sportsbook acceptance needs a
pending-wager liability account that requires its own approval. Corrections use linked reversal;
journals are never edited.
