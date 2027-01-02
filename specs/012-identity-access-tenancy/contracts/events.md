# Facts and guards — proposed contract

Kafka stays disabled and ADR-028 keeps its four publishers. S01, S02 and S03 write facts with the change and offer them by
an authenticated read with a position. Nothing relays them.

## Guards: asked, not heard

| Question | Asked by | Of | If there is no answer |
| --- | --- | --- | --- |
| May this principal do this here, now | gateway | S02 | denied |
| Are these live sessions still valid | S35 | S02 | data stops at the limit |
| Does the person responsible for this rule still have authority | S13 | S02 | the rule pauses and publishes nothing |
| What is this book, tenant or host | S02, gateway | S01 | denied after 5 s |
| Which account has this subject here | S02 | S03 | account permissions denied |
| Which policy is in force | S03, S02 | S01 | denied |
| Is this account eligible | owner of the operation | S04, S05, S18, through or beside S03 | `UNAVAILABLE`, denied |

A fact may make a reader ask sooner. It never replaces the question.

## Envelope

The fields of `docs/architecture/flows-and-contracts.md`, with these rules:

- `eventId` = `DerivedId.of("<service>-fact/1", producer, tenantId, aggregateType, aggregateId, eventType, aggregateVersion, securityEpoch)`. The epoch is
  part of it so that a version reissued after a restore gives another identifier.
  For a fact with a book, the book is part of it. Platform facts, which have no tenant, state the fixed word `platform`.
- Unique `(aggregate_id, event_type, aggregate_version)`, `payload_hash` stored (RB-7 form).
- `tenantId` is null only for facts of the platform; `bookId` only for facts without a book.
- `actor` is kind and opaque identifier; `presenter` is the workload.
- `schemaVersion` starts at 1. Additions are optional fields. A reader ignores unknown fields and unknown types.

S01 and S02 use tables of their own, as S06 does, because the shared `Outbox` needs a book. S03 facts always have a book and use the
shared `Outbox`. The shared module is not changed.

## Names after review

| Proposed in the request | Final name | Owner | Note |
| --- | --- | --- | --- |
| TenantCreated | `TenantProvisioned` | S01 | |
| | `TenantSuspended`, `TenantReactivated` | S01 | added: they affect every book |
| BookCreated | `BookProvisioned` | S01 | says that the book is not operational |
| BookActivated, BookSuspended | the same | S01 | first activation and reactivation differ by a field |
| | `BookOperatorChanged`, `DomainBindingChanged` | S01 | added: both move authority or trust |
| PolicyVersionPublished | the same | S01 | with bundle, level, version, start |
| JurisdictionChanged (card) | the same | S01 | |
| IdentityCreated | the same | S02 | when the subject is active, not when it is pending |
| SubjectLocked | `SubjectLocked`, `SubjectUnlocked`, `SubjectDisabled` | S02 | |
| CredentialChanged | the same | S02 | kind of method, no value |
| ExternalIdentityLinked, ExternalIdentityUnlinked | the same | S02 | issuer, without the external subject |
| SessionsRevoked | the same | S02 | reason and count |
| RoleAssignmentChanged | `AccessGranted`, `AccessRevoked` | S02 | two facts; a reader must not have to compare |
| | `RolePublished`, `RoleWithdrawn`, `AccessRestricted`, `AccessRestrictionLifted`, `IntegrationChanged` | S02 | added |
| PlayerRegistered | dropped | | In this model registering is `IdentityCreated` and joining is `PlayerAccountOpened`. The name in the card would be a third word for one of them |
| PlayerAccountOpened | the same | S03 | |
| MembershipActivated | dropped | | the account is the membership |
| MembershipSuspended | `PlayerAccountSuspended`, `PlayerAccountReleased`, `PlayerAccountRestricted` | S03 | |
| PlayerAccountClosed | `PlayerAccountClosed`, `PlayerAccountReopened` | S03 | |
| ProfileUpdated (card) | the same | S03 | names of changed fields, no values |
| | `ProtectiveCaseOpened`, `ProtectiveCaseEnded` | S03 | added |

The service cards still have the older names. Changing them is task T105, after approval.

## Never in a fact

Passwords, hashes, handles, tickets, tokens, codes, keys, TOTP secrets, credential identifiers of a passkey, email, telephone,
name, address, network address, the external subject, or free text of a reason. The reason is stored at the owner; the fact has its code.

## Order and replay

Facts of one aggregate are ordered by its version. A reader applies a version once and only upwards. Positions become visible in
commit order under the lock of the head of the producer, or the reader reads again with an overlap, as S35 does with S13. The choice is
made for each service in its checkpoint and tested with a transaction that commits late.

After a restore the producer starts a new epoch, and readers read the state again (`GET /directory`, or the state reads of S02 and S03).
A position of an earlier epoch is answered with `POSITION_EXPIRED`. A position beyond the last fact of the current epoch is answered with
`POSITION_AHEAD`, not with an empty page.
