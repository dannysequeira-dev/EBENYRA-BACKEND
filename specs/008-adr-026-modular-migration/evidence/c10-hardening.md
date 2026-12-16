# C10 (T10.8): hardening after the two independent reviews

Base: `9851a24` plus the uncommitted amendment. Test, gate, documentation and one tiny-signature change only. No
production behaviour, SQL, schema, migration, HTTP or persisted contract changes; every golden is unchanged; no rule is
loosened. Every new or changed rule has a violating and a compliant fixture, and a test that shows the compliant
fixture is actually inspected (the rule selects something).

## 1. Lift admission tests

`QuarantineLiftAdmissionRaceIT`, second test. It could pass through `RECOVERY_EPOCH_MISMATCH` before any admitted context
existed (the path that the old code also refused), because `LaterIncident.reconciling` waits a fixed two seconds for the
lease and the check of the admitted context was conditional.

- The hook that places the later incident now also waits, with the bounded poll of `Kernel.await` (30 s, no sleep of its
  own), until the lease of the service is at the later epoch in `RECONCILING` for the later incident, and until the gate
  row of the service carries the same epoch. The gate row stays `FENCED` while the lease is reconciling (that is what
  admits a quarantine or a lift, `JdbcAdmissionGate`), so the poll compares the epoch, not the phase. A first version that
  waited for `RECONCILING` in the row timed out; the failure is the evidence of that.
- The assertions are unconditional: an admitted context exists, its epoch differs from the signed epoch and its incident
  is the later one and not the signed one, the gate did not refuse, the refusal code is `INCIDENT_MISMATCH` or
  `LIFT_MISMATCH` (the comparison inside the transaction), no lift row exists and the evidence port was not called.
- `QuarantineLiftAdmissionIT`: the number of admissions of the observed gate is captured before the retry and the repeat
  and must be the same after them: a replay takes no admission.

## 2. Gate

| Change | Where | Violating fixture | Compliant fixture |
|---|---|---|---|
| A fenced service uses nothing of `org.springframework.transaction` and nothing of `java.lang.reflect`; the one allowed use is `TransactionSynchronizationManager.isActualTransactionActive` (any other member of that class is refused) | `ArchitectureRules.fencedServicesOpenNoTransactionAndDoNotReflect`, run for Ledger, Reconciliation, Transactions, Wallet | `violations.transactionapi`: `TemplatingHandler`, `ManagingHandler`, `AnnotatedHandler`, `SynchronizingHandler`, `ReflectingHandler` | `compliant.integration.http.HttpCounterNotifier` (the read), asserted to be the only access to the manager |
| The `UnitOfWork` allow list is matched by full signature (name and parameter types) | `ArchitectureRules.ADMITTED_OR_READ_ONLY_ENTRY_POINTS`, `fencedServicesWriteOnlyAdmitted` | `violations.unadmitted.OverloadingHandler`, through `OverloadedUnitOfWork.admitted(AdmissionMode, Supplier)` | `compliant` `AdmittedContextHandler`, `AdmittedCountingHandler`; a test pins the six signatures to the declared methods of `UnitOfWork` and shows that `required`, `run` and `call` are the only ones left out |
| `AdmittedContext` joins the inventory of admission types; domain-service may receive it, the core may not | `ArchitectureRules.ADMISSION`, `ModularRules.admissionIsNotDecidedInTheDomain` | `violations.admissioncontext.ContextDecidingPolicy` (core) | `compliant` `AdmittedContextHandler` (domain service) |
| A modular domain-service does not use `IdempotentCommands` | `ModularRules.domainServiceHoldsNoStoredDocuments` | `violations.storeddocuments.DocumentStoringServiceImpl` | the compliant domain service |
| `domain.service.policies` depends only on the JDK, common-domain and itself | `ModularRules.policiesKnowOnlyThePrimitives` | `violations.policydeps`: `PortAwarePermissions`, `ServiceAwarePermissions`, `DtoAwarePermissions`, `CoreAwarePermissions` | `compliant.domain.service.policies.CounterPermissions`; the three services' own permission classes |
| `dataaccess.outbox` and `dataaccess.inbox` are flat: nothing below them, so `outbox.entities` or `inbox.adapters` is not accepted by the aggregate pattern | `ModularRules.classesSitInSemanticPackages` | `violations.placement`: `OutboxRow`, `StrayInboxAdapter` | `compliant.dataaccess.outbox.CounterOutboxNotifier`, `compliant.dataaccess.inbox.CounterInboxNotifier` |
| POM gate: dependencies declared in `<profiles>` are read like any other and judged by the same checks | `Reactor.declaredIn`, `Reactor.declared` | a temporary POM whose profile declares the outbox, which an executable of a service that does not wire it must refuse; a parent that supplies it through a profile | the real reactor (no profile exists today) |
| POM gate: a group or artifact that is a property (`${`) or missing is refused in any POM of the reactor | `ModuleGraph.coordinateViolations` | synthetic reactor with `${project.groupId}`, `${outbox.artifact}` and a missing group | the real reactor passes and declares more than fifty dependencies |

Standard check for the outbox and inbox (`docs/engineering/modular-service-architecture.md`, the data access layout):
`outbox/` and `inbox/` are listed as flat directories, while the aggregates have `entities/`, `repositories/`, `mappers/`
and `adapters/`; so the tightening is specific and was made. The existing production outbox classes sit directly in
`dataaccess.outbox`, so no production class changed.

Skipped, with the reason (part of item 2f): the property check judges coordinates, not versions, scopes or imported
dependency management; resolving those needs the effective POM, which is a larger change and is already covered by the
resolved dependency list that the matrix judges. Recorded in `docs/engineering/architecture-testing.md`, Limits.

## 3. `MoneyPermissions.reserve`

`reserve(Enum<?> product)` is now `reserve(String productName)`. `MoneyServiceImpl` passes the name of the core product
and of the stored reservation's product; the permission string is identical (`money:reserve:` followed by the name).
`MoneyViewsTest` calls it with the name, for every core product and for the two request enum constants.

## 4. Documentation

- `docs/delivery/release-blockers.md`: the stale limit about the lift corrected (since `4172b91` the gate row is read first by
  `admittedWith`), and a new section that registers the open recovery items so that they are not lost after the merge: the
  epoch read before admission in `QuarantineServiceImpl` and `ReassertionServiceImpl` (not fixed), `LIFT_NOT_STATED`
  retryable although the control plane may refuse with a 4xx, the optional database check of `lift_epoch` (a forward
  migration that needs owner approval), and the external dependencies of `dataaccess`, `messaging` and `integration`
  that the module graph does not restrict.
- `docs/engineering/architecture-testing.md`: the rows and limits above.
- `c10-lift-admission.md`: points to this file for the hardened allow list and the deterministic race test.

## 5. Results

See the record at the end of the report of this change: the format gate, the full `docker compose run --rm test`
(unit, architecture and integration) and the Markdown lint are recorded there with their actual counts.

## Focused independent review of `70e7842..af7faf9` (owner request, 2026-12-15)

Read-only architecture and security/recovery reviews of the final hardening changes. Neither found a regression or a
blocking correctness issue. Confirmed: the admission race tests wait without sleeping, assert unconditionally and fail
against the earlier behaviour; the fenced-write rule is matched by full signature; the Spring transaction and reflection
restriction rejects no production code; the POM checks read profiles and refuse computed coordinates; permission strings
are unchanged; the lift correction is untouched (`git diff 70e7842 af7faf9` over the shared admission modules and the
Transactions domain service shows only `MoneyPermissions` and `MoneyServiceImpl`).

Non-blocking observations, not changed here and carried into the follow-up scope
([spec 009](../../009-recovery-admission-hardening/scope.md)): the reflection ban does not list `java.lang.invoke`; the
transaction-manager exception compares the owner class by name, not by assignability; a fenced service may still implement
`UnitOfWork` or write in autocommit (the database triggers are the backstop); `jakarta.transaction.Transactional`, raw
`DataSource` use and a service calling `set_config('ebenyra.admission', ...)` are not restricted; the POM checks do not judge
exclusions, dependency management or property-given versions, and resolve parents by artifact id only; `LaterIncident` keeps
fixed sleeps in a shared helper.

