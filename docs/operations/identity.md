# Operating identity (S02)

Synthetic sandbox only. No production, availability or recovery-objective claim.

## Configuration

| Setting | Meaning | Missing or wrong |
| --- | --- | --- |
| `EBENYRA_SECURITY_EPOCH_FLOOR` | Lowest stored epoch with which the service opens | No start |
| `EBENYRA_DB_URL`, `_APP_PASSWORD`, `_OWNER_PASSWORD` | `db_identity` | No start |
| `EBENYRA_CALLER_EDGE_SHA256` | Digest of the edge token; the edge holds `identity:edge` | Every call refused |
| `EBENYRA_TENANCY_URL`, `_TOKEN` | Directory of S01; the caller `identity` holds `tenancy:directory.read` only | Every book denied |
| `EBENYRA_CALLER_IDENTITY_SHA256` (set at S01) | Digest of that token | S01 refuses S02 |
| `EBENYRA_MAIL_URL`, `_TOKEN` | Mail service | Registration and recovery refused; notices stay queued |
| `EBENYRA_ATTEMPT_PEPPER` | HMAC secret of the attempt counters, 32 characters or more | No start |
| `EBENYRA_DECISION_KEY_1`, `EBENYRA_DECISION_KEY_VERSION` | Base64 of at least 32 bytes: HMAC of the request hash in the record of decisions | No start |
| `EBENYRA_FACTOR_KEY_1`, `_FACTOR_KEY_VERSION` | Base64 of 32 bytes that seals second-factor secrets | No factor can be enrolled or checked |
| `EBENYRA_GOOGLE_ISSUER`; `ebenyra.identity.google.clients.<tenant>.id`, `.secret` | Google sign-in, one client per tenant | Unavailable for that tenant |
| `EBENYRA_MINIMUM_RESPONSE` | Shortest answer of the calls that hash, default 750ms | No start if below the processor time of one verification (cheapest of three at start) times the places that share a processor |
| `EBENYRA_WEBAUTHN_RP_ID`, `_ORIGINS` | Relying party and exact origins of the staff host | Every passkey refused |
| `EBENYRA_ENVIRONMENT`, `EBENYRA_DEPLOYMENT` | What a bootstrap statement has to name | Every statement refused |
| `EBENYRA_ARGON2_MEMORY_KIB`, `_ITERATIONS`, `_PARALLELISM`, `_PERMITS` | Hashing, defaults 47104, 2, 1, 4 | No start below 19456 and 2 |

Plain HTTP to S01 or the mail service needs `EBENYRA_TRANSPORT_INSECURE_ALLOWED=true`, in an isolated sandbox only.
Memory: permits times memory-kib (184 MiB with the defaults) on top of the service; the sandbox limit is 768 MiB.

## Alerts

| Alert | Meaning | Action |
| --- | --- | --- |
| `IdentityClosed` | Stored epoch missing or below the floor | Follow "Restore". Never lower the floor |
| `IdentityDirectoryStale` | No confirmed directory for 10 s or more: every book is denied | Check S01, its credential and the network. No restart is needed |
| `IdentityDirectoryDiffers` | S01 showed another history than S02 had read | Treat as an undeclared restore of S01. Find out before restarting S02: a restart forgets the copy |
| `IdentityNoticeStuck` | A security notice has waited more than 5 minutes | Check the mail service. Notices are kept and retried (10 s, doubling to 1 h) |
| `IdentityBootstrapUsed` | A signed statement was accepted in the last 24 hours | Confirm with both holders that they signed it. If not, treat the keys and the release as compromised |
| `IdentityImportPending` | A new epoch waits for the import from S01 for 5 minutes | Check S01, its credential and the network. The service admits nothing meanwhile |
| `IdentityStaffContained` | More than 5 people of staff locked or disabled within an hour | Confirm with the people who did it |
| `IdentityRecoveryStatementUsed` | A statement of a tenant recovery authority was used | Confirm with both holders of that tenant |
| `IdentityContainmentLimit` | A caller asked for more than 3 locks or 3 disablings in an hour | Find out who uses that credential before doing anything else |

`BUSY` answers mean that all hashing places are taken. Add capacity; never lower the parameters below the floor.
`TRY_LATER` is a delay or limit; it ends by itself. After wrong passwords of a name and source: at most 5 minutes. Over
all names, in the windows of `Throttle` (`ebenyra.identity.limits.*`): 100 failures of one source and 500 of one IPv4
/24 or IPv6 /48. Above 2000 failures of one realm, or 1000 registrations, recoveries or provider starts, only the
sources that failed or asked little themselves (under 3, and under 30 for their /24 or /48) are still heard, and
sign-in is slowed: a realm is never closed to everyone, so a widely spread flood is bounded by these figures for each
network only. A known browser is not held by these. The password asked inside a live session (step-up, change) has its
own counter: 5 failures for each session. Ten wrong second-factor codes of a subject in 24 hours close the factor for
new browsers; a password change made with the factor clears it, recovery by mail does not.

Notices and the purge run on a thread of their own, a dispatch ends after 10 s plus one delivery, so a mail service that
hangs does not delay the directory refresh.

A source address is required and read strictly (an IPv6 address counts as its /64). The edge states it; it is never taken
from the client. Changing `EBENYRA_ATTEMPT_PEPPER` forgets the running counters. Changing the factor key needs the old
version to stay configured (`ebenyra.identity.factor-keys.<n>`) while secrets sealed with it exist.

## Bootstrap and replacement (ADR-032)

The two public keys are read from the image (`bootstrap/authority-keys.properties`), never from the configuration. This
repository names none, so no statement is accepted by an image built from it and no deployed sandbox can be
bootstrapped. Keys marked `synthetic=true` are refused unless insecure transport is allowed. Tests generate keys of
their own.

A statement is lines of `key=value`, joined with `\n`: `purpose` (`BOOTSTRAP` or `REPLACEMENT`), `environment`,
`deployment`, `epoch`, `id` (a new UUID), `expires` (at most 24 h ahead), `email` (two different for a bootstrap, one
for a replacement) and, for a replacement only, `lock` (an administrator who came by a bootstrap statement) as often as
needed. Each holder signs these bytes with Ed25519. `POST /bootstrap` takes the statement and both signatures; its
permission `identity:bootstrap` is held by no deployed caller.

No human path of administration is deployed: no presenter, signing key or authority key is configured.

An enrolment after an unlock or a factor reset takes two single-use values: the token mailed to the verified address of
the subject, and the `handoverCode` answered once to the approver, who hands it over outside that mailbox. Neither
enrols anything alone. A lost handover code is replaced by a new reset.

## Restore

1. Raise `EBENYRA_SECURITY_EPOCH_FLOOR` above the epoch of the backup. This is the first step, before the database.
2. Stop the service, restore `db_identity` (`pg_dump` as `identity_backup`; restore as for the other services).
3. Start it. It answers `CLOSED_MODE` to everything except health and metrics.
4. As the database owner, set `security_epoch.epoch` to the floor. The service then ends every session, removes every
   token and known browser and holds every active subject (`RECOVERY_HOLD`).
5. The new epoch admits only its status and the import: every other call answers `503 IMPORT_PENDING`. S02 reads
   `GET /subject-security` of S01 every 2 s (`ebenyra.identity.import-delay`) and, once, restricts again what the backup
   lost: locks, disablings and changed credentials of staff, administration marks and the newest recovery key of each
   tenant. A lost enabling leaves the grants waiting for their tenant. It unlocks and grants nothing. Without
   `EBENYRA_TENANCY_URL` the service stays closed. The caller `identity` of S01 needs `tenancy:subject-security.read`.

   The import stays pending, and the log names why, when S01 witnessed nothing (`NOTHING_WITNESSED`), holds that the
   history differs (`ALARM`) or has a copy that ends before the backup does (`COPY_BEHIND_BACKUP`). S02 publishes
   nothing while pending, so the copy does not advance. To import what S01 holds nevertheless, both holders of the
   offline authority keys sign a statement with `purpose=IMPORT_OVERRIDE`, `environment`, `deployment`, `epoch`, `id`
   and `expires` (24 hours at most), and it is sent to `POST /internal/v1/identity/import-override` by a caller with
   `identity:bootstrap`. It is used once and audited (`epoch.import.override`). What the copy lacks is then not
   restricted again: review staff locks, disablings and credential resets of the lost interval by hand.
6. Re-attestation: bootstrap platform administrators; factor reset of held staff (two of them); a platform recovery
   opening that revokes unattested tenant-administrator grants; recovery administrators appoint with a tenant statement;
   tenant administrators confirm the other grants (`identity:grant.confirm`). A bootstrap that names a person who is
   staff already leaves their earlier grants waiting for their tenant. A tenant recovery key older than the one
   S01 saw signs nothing; only the witnessed key can be registered again (two platform administrators). There is no
   statement that attests a whole tenant at once. Players stay held until C4.

`scripts/identity-smoke.sh` drills steps 1 to 5 in the image gate. An undeclared restore is not detected by S02 alone;
the witnesses are C3 (ADR-032).

## Platform roles

The templates `Platform Policy Author` (`tenancy:policy.write`) and `Platform Change Approver`
(`tenancy:change.approve`) are given by a Platform Administrator with the usual second person. Publishing platform policy
and reactivating or reconfirming a tenant take a requester and an approver who are different people; the Platform
Administrator requests the tenant state (`tenancy:tenant.write`), a holder of the approver role decides.

## Secrets and personal data

Synthetic data only. Handles, device cookies and one-time tokens and recovery codes (80 random bits) are stored as SHA-256;
passwords as Argon2id; second-factor secrets are sealed with AES-256-GCM. Logs,
metrics, facts and audit hold no address, handle or token. A source address is kept cut to its network in the audit and
under HMAC in the attempts, which are removed after 48 hours.
