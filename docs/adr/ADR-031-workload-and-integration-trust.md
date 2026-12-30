# ADR-031 — Workload and integration trust

Status: **accepted** for development and the synthetic sandbox by the owner on 2026-12-30 (D012-5; [mandate](../../specs/012-identity-access-tenancy/owner-mandate.md)). Not a G3 or G6 approval. Contract: [integration-workload](../../specs/012-identity-access-tenancy/contracts/integration-workload.md).

## Context

`ServiceAuthFilter` is sound for services: it fails closed, has tested rotation and is part of the approved financial boundary. It has no
notion of a person, and tokens in the sandbox are shared between targets (F2, F3).

## Decisions

1. Keep it as the way in for every service. No change of its meaning, and none at all for financial services.
2. Add an **edge authentication hook** in a new module `infrastructure/edge-authentication`, which only `api-gateway` may use. `infrastructure/platform` is linked by financial services and stays as it is; if that proves impossible, the owner is asked again. Routes of its table state how each is
   authenticated. A new architecture rule and a violation fixture hold that no other deployable declares it. This is a change of a security
   mechanism and needs this approval by name.
3. Add `delegation: required` for a caller entry, in the module `infrastructure/delegated-context`.
4. One credential for each pair of caller and target in the nonfinancial services, checked by a gate.
5. Integrations are principals of S02 with digests of random secrets, and enter only at `/partner/**`.
6. S02 stays able to start without S01 or S03, and S01 without S02: each authenticates workloads from its own configuration.
7. A takedown credential at S14 for the hours in which S02 or S01 does not answer (D012-22).

## Options not taken

| Option | Why not |
| --- | --- |
| Exempt the edge paths with `SelfAuthenticatedPath` | It exists for one handshake and is pinned to the live gateway. Many exempt paths would hide a forgotten check |
| mTLS, mesh or issued workload identity | Needs certificate or platform infrastructure (ADR-016 open). The contract allows it later without a change of claims |
| Signatures of integrations on each request | Better against theft in transit, but each partner must implement it. TLS and a scoped, expiring secret come first; reconsider for payments and casino, whose providers often define their own |
| Reuse `common-recovery-trust` | Its keys and statements authorize recovery of money. Mixing them with sign-in widens both |

## First start: the circle between S01 and S02

S01 needs an authorized person, S02 needs a tenant. The circle is opened once: S02 creates the staff realm and two platform invitations from the
governed bootstrap (ADR-032). Platform permissions need no tenant. Those two people then provision the first tenant at S01. There is no bootstrap
credential at S01. Until C3 exists, S01 is reachable only by its tests and by one sandbox caller with an expiry date, which C3 removes. That caller can prepare an organization but cannot be two people, so no deployed book leaves `DRAFT`.

## Amendment 2026-12-30 (owner mandate)

ServiceAuthFilter and financial authentication are unchanged; if a design would weaken them, a compliant alternative is chosen. Details: [design closure](../../specs/012-identity-access-tenancy/design-closure.md).
