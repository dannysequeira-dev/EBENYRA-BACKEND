# Integration and workload identity — proposed contract

## Four kinds of principal

| | Player | Staff | Integration | Workload |
| --- | --- | --- | --- | --- |
| Who | a customer of books | a person who works | a system of another company | a service of EBENYRA |
| Created by | registration | invitation | two staff members | deployment |
| Realm or register | player realm | staff realm | register of S02 | service configuration, name in S02 |
| Proof | session cookie | session cookie with MFA | credential at the partner host | credential for one target |
| Authority from | fixed self-service permissions and own account | grants | grants in one tenant | permissions in the target's configuration |
| Life | until disabled | until disabled | expiry is mandatory | rotation by configuration |
| Reaches | own data in one book | granted scopes | granted books and operations | its targets |
| Never | staff permissions | player permissions | human sessions, administration | sign-in, or a grant of a person |

## Integrations

Types: `ODDS_FEED`, `SPORTS_FEED`, `CASINO`, `PAYMENT`, `PARTNER`. Only `ODDS_FEED` can be granted something in this spec,
because only S08 has an integration interface. The others can be registered and hold no permission.

```mermaid
stateDiagram-v2
  [*] --> REQUESTED
  REQUESTED --> ACTIVE : second person approves
  REQUESTED --> REJECTED
  ACTIVE --> SUSPENDED : one person
  SUSPENDED --> ACTIVE : two people
  ACTIVE --> RETIRED
  SUSPENDED --> RETIRED
```

Credential: `ISSUED`, `ACTIVE`, `RETIRING`, `REVOKED`, `EXPIRED`.

| Step | Rule |
| --- | --- |
| Generate | 256 random bits by S02, with a non-secret prefix and identifier: `ebi_<id>_<secret>`, so that secret scanners recognise it |
| Disclose | Once, to the approved requester, at `L2` or more with recent authentication, `no-store`. If the answer is lost, the credential is revoked and another is issued. The secret is not kept for a retry |
| Store | SHA-256 digest, identifier, creator, expiry |
| Verify | By identifier, then compare digests in constant time |
| Rotate | A second credential; the first becomes `RETIRING` for at most 7 days (proposed) and shows its last use |
| Revoke | At once for both, by one person. Effective within the limit for mutations |
| Expire | At most 365 days (proposed). Warning by metric 30 days before |
| Limit | Rate and places by integration, by tenant and by book |

An outbound secret, one that EBENYRA must present to a partner, cannot be stored as a digest. It needs a secret store that is
not selected (ADR-016). It is out of scope and a gap for S27 and S30.

**S08.** Today S08 takes the provider from the caller name. After the change the caller is `api-gateway` and the provider
comes from the originator: S08 keeps a versioned binding of integration identifier to `providerId`. `providerId` in receipts,
sequences and mappings stays the same, so no stream is reset. Its own pulls from a provider (SSE) do not change.

**Casino.** `docs/delivery/casino-integration.md` needs two proofs at once, the integration and a player session bound to it. The
context can carry both later (an `INTEGRATION` principal with an account binding). Not designed further here.

## Workloads

Kept: `ServiceAuthFilter`, digests in configuration, two digests for rotation, permissions and scopes in the target.

Changed for the nonfinancial services:

1. **One credential for each pair of caller and target.** Findings F2 and F3 of the [inventory](../evidence/c0-inventory.md):
   today a service that receives a shared token could use it elsewhere. A check in the sandbox and in the gates
   compares the digests of all services and fails if two targets share one.
2. **Delegating callers.** A caller entry gets `delegation: required`. Only `api-gateway` has it at first. Its permissions are
   then a ceiling and not a grant, and it has no scopes of its own.
3. **Service name.** Each service states its own name, against which `aud` is compared.

Not changed: how financial services authenticate, `Ebenyra-Recovery-Epoch`, the shared token of Transactions at Wallet
and Ledger. The last is reported (gap G-12) because it has the same weakness and is outside this authority.

No mutual TLS, service mesh or issued workload token is proposed. They need certificate or platform
infrastructure that ADR-016 has not selected. Transport security stays mandatory outside the sandbox.

## Confused deputy: what stops it

| Attempt | Stopped by |
| --- | --- |
| S13 uses a trader's context at S14 | `aud` is S13 |
| A service that saw a context replays it to S13 | `presenter` is `api-gateway`, whose credential it lacks |
| A client sends a context header | Removed at the gateway; refused by an owner from a caller that is not delegating |
| The gateway asks for more than the route needs | S02 knows which targets and permissions each presenter may ask for; the owner has its ceiling |
| A trader of A names book B in the body | The scope of the context is A; refused |
| S13 names a false originator to S14 | Not stopped. S14 records it as a statement of S13 and grants nothing for it |
| A compromised gateway | It sees passwords, codes and handles that pass through it, and can act for those people within its ceilings. Residual risk R-02 |

## Compatibility and cutover

| Mode of a caller entry | Meaning |
| --- | --- |
| `workload` (default) | As today. A context is refused |
| `delegation: required` | Context needed. The credential alone gives nothing |

During the change a service has the old caller `operations` and the new caller `api-gateway` with different
credentials. Nothing converts one into the other. Each route group of the gateway has one mode:

| Mode of a route group | Client sends | Gateway sends |
| --- | --- | --- |
| `legacy` | The old token, as today | That same token. The gateway never holds it |
| `delegated` | Cookie and scope | Its own credential and a context |

Going back means `legacy` for that group **together with a client that sends the old token again**. It is no silent switch: it returns to one shared
credential without persons, and what is written meanwhile has no originator. The gateway refuses to start with a `legacy` group unless the sandbox flag is set. It is possible only until the
checkpoint of that group is accepted: then the service loses its `operations` entry, because as long as that exists, its holder can call the service directly without person or MFA. The live routes of S35 are a group of their
own and stay `legacy` until C5a. The gateway is
never given the `operations` token to use for signed-in people, because then its checks alone would separate the books. After the removal the
answer to a fault is to repair forward, closed meanwhile. C7 shows that no entry is left. The caller `operations` of Reconciliation has another
purpose and another credential, and is not touched.

| Caller entry of today | End state |
| --- | --- |
| `player` in S35 and gateway | removed |
| `operations` in S13, S14, S35 and gateway | removed |
| `operations` in S06, S07, S08, S10, S11, S12 | removed with C5b (D012-17); otherwise it stays, and is listed as a gap |
| takedown at S14 (D012-22) | new, internal, `board:withdraw` and `board:read` only |
| `experience:rebuild`, S14 reconcile | a runbook credential of their own, internal network only |
| `synthetic-reference-a` in S08 and gateway | replaced by an integration of S02 |
| workload callers between services | same names, separate credentials |
| callers of financial services | unchanged |
