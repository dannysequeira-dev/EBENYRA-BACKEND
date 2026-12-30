package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Controlled violations of the modular Rich rules. The production services pass them, so these fixtures are what shows
 * that each rule can fail: it accepts a compliant service and names an offender.
 */
class ModularRuleDetectionTest {

    private static final String MODULAR = "com.ebenyra.archfixtures.modular.";
    private static final String COMPLIANT = MODULAR + "compliant";
    private static final String VIOLATIONS = MODULAR + "violations.";

    private static final Set<String> ALL_KINDS = Set.copyOf(Registry.MODULAR_KINDS.keySet());

    private static JavaClasses classesOf(String root) {
        JavaClasses classes = new ClassFileImporter().importPackages(root);
        assertThat(classes).as("fixtures under %s", root).isNotEmpty();
        return classes;
    }

    private static Arguments violation(
            String name, String fixture, BiFunction<String, JavaClasses, ArchRule> rule, String... offenders) {
        return Arguments.of(name, fixture, rule, List.of(offenders));
    }

    static Stream<Arguments> violations() {
        return Stream.of(
                violation(
                        "domain service carries a Spring stereotype",
                        "stereotype",
                        (root, scope) -> ModularRules.domainServiceIsPure(root, true),
                        "AnnotatedServiceImpl"),
                violation(
                        "domain service reads files",
                        "servicefiles",
                        (root, scope) -> ModularRules.domainServiceIsPure(root, true),
                        "FileReadingServiceImpl"),
                violation(
                        "domain signs and reads the environment",
                        "domainsecrets",
                        (root, scope) -> ArchitectureRules.holdsNoSecrets(root + ".domain"),
                        "SigningHandler",
                        "EnvironmentPolicy"),
                violation(
                        "controller uses a worker",
                        "sliceapplication",
                        (root, scope) -> ModularRules.adapterSlicesAreIndependent(root, true),
                        "WorkerCallingController"),
                violation(
                        "integration kinds depend on each other",
                        "sliceintegration",
                        (root, scope) -> ModularRules.adapterSlicesAreIndependent(root, true),
                        "MeteredStep"),
                violation(
                        "listener uses a publisher",
                        "slicemessaging",
                        (root, scope) -> ModularRules.adapterSlicesAreIndependent(root, true),
                        "ForwardingListener"),
                violation(
                        "outbox and aggregates depend on each other",
                        "sliceoutbox",
                        (root, scope) -> ModularRules.adapterSlicesAreIndependent(root, true),
                        "TallyOutbox",
                        "InboxReadingStore"),
                violation(
                        "data access maps HTTP statuses",
                        "dataaccesshttp",
                        (root, scope) -> ModularRules.dataaccessHasNoWeb(root, true),
                        "StatusStore",
                        "ErrorMappingStore"),
                violation(
                        "messaging calls another system",
                        "messagingremote",
                        (root, scope) -> ModularRules.messagingHasNoRemoteClient(root, true),
                        "HttpPublisher"),
                violation(
                        "backlog gauges outside Transactions",
                        "metricsoutside",
                        (root, scope) -> ModularRules.applicationMetricsHoldOnlyBacklogGauges(root, false),
                        "BacklogGauges"),
                violation(
                        "outbox relay restores",
                        "relayrecovery",
                        (root, scope) -> ArchitectureRules.routineSchedulingNeverReachesRecovery(root),
                        "RestoringRelay"),
                violation(
                        "core uses Spring",
                        "coreframework",
                        (root, scope) -> ModularRules.coreIsPure(root),
                        "SpringAwareCounter"),
                violation(
                        "core uses a technical port",
                        "coreport",
                        (root, scope) -> ModularRules.coreIsPure(root),
                        "TransactionalPolicy"),
                violation(
                        "core reads files",
                        "corefiles",
                        (root, scope) -> ModularRules.coreIsPure(root),
                        "FileReadingPolicy"),
                violation(
                        "domain service queries",
                        "servicedriver",
                        (root, scope) -> ModularRules.domainServiceIsPure(root, false),
                        "QueryingServiceImpl"),
                violation(
                        "domain service serializes",
                        "servicejson",
                        (root, scope) -> ModularRules.domainServiceIsPure(root, false),
                        "SerializingMapper"),
                violation(
                        "domain service without E1 reads statements",
                        "servicetrust",
                        (root, scope) -> ModularRules.domainServiceIsPure(root, false),
                        "TrustingHandler"),
                violation(
                        "domain service without E1 verifies",
                        "verifierservice",
                        (root, scope) -> ModularRules.admissionIsNotDecidedInTheDomain(root, false),
                        "VerifyingHandler",
                        "LiftVerifier",
                        "ReopeningVerifier"),
                violation(
                        "core states an admission mode",
                        "admissioncore",
                        (root, scope) -> ModularRules.admissionIsNotDecidedInTheDomain(root, true),
                        "AdmittingPolicy"),
                violation(
                        "domain service reads the fence",
                        "admissionservice",
                        (root, scope) -> ModularRules.admissionIsNotDecidedInTheDomain(root, true),
                        "FenceReadingHandler"),
                violation(
                        "controller calls an Impl",
                        "controllerimpl",
                        (root, scope) -> ModularRules.applicationUsesOnlyInputPortsAndDtos(root, true),
                        "ImplCallingController"),
                violation(
                        "controller reads an aggregate",
                        "controllercore",
                        (root, scope) -> ModularRules.applicationUsesOnlyInputPortsAndDtos(root, true),
                        "AggregateReadingController"),
                violation(
                        "controller calls an adapter",
                        "controlleradapter",
                        (root, scope) -> ModularRules.applicationUsesOnlyInputPortsAndDtos(root, true),
                        "AdapterCallingController"),
                violation(
                        "controller queries",
                        "controllerjdbc",
                        (root, scope) -> ModularRules.applicationUsesOnlyInputPortsAndDtos(root, true),
                        "QueryingController"),
                violation(
                        "DTO, input port, permission name and controller depend on the core",
                        "dtocore",
                        (root, scope) -> ModularRules.applicationContractsHideTheCore(root),
                        "DirectedLine",
                        "DirectedView",
                        "DirectedService",
                        "DirectedPermissions",
                        "DirectedController"),
                violation(
                        "adapter depends on adapter",
                        "adaptercoupling",
                        (root, scope) -> ModularRules.outboundAdaptersAreIndependent(root, true),
                        "CoupledStore"),
                violation(
                        "adapter uses an implementation",
                        "adapterinternals",
                        (root, scope) -> ModularRules.outboundAdaptersSeeOnlyContracts(root, true),
                        "ImplReadingStore"),
                violation(
                        "adapter that does not drive the application uses an input port",
                        "drivingadapter",
                        (root, scope) -> ModularRules.outboundAdaptersSeeOnlyContracts(root, true),
                        "CommandingStore",
                        "CommandingClient",
                        "CommandingPublisher"),
                violation(
                        "integration and messaging use a database",
                        "adapterdatabase",
                        (root, scope) -> ModularRules.adaptersBeyondDataaccessUseNoDatabase(root, true),
                        "QueryingNotifier",
                        "PersistingPublisher"),
                violation(
                        "input port exposes an entity",
                        "portentity",
                        (root, scope) -> ModularRules.inputServicePortsExposeNoEntity(root),
                        "expire(",
                        "latest(",
                        "all("),
                violation(
                        "fenced service writes without admission",
                        "unadmitted",
                        (root, scope) -> ArchitectureRules.fencedServicesWriteOnlyAdmitted(root),
                        "RequiringHandler",
                        "RunningHandler",
                        "CallingHandler",
                        "CallReferencingHandler",
                        // An overload of an allowed name that the interface does not declare.
                        "OverloadingHandler"),
                violation(
                        "fenced service opens a transaction of its own or reflects",
                        "transactionapi",
                        (root, scope) -> ArchitectureRules.fencedServicesOpenNoTransactionAndDoNotReflect(root),
                        "TemplatingHandler",
                        "ManagingHandler",
                        "AnnotatedHandler",
                        "SynchronizingHandler",
                        "ReflectingHandler"),
                violation(
                        "core sees what admission granted",
                        "admissioncontext",
                        (root, scope) -> ModularRules.admissionIsNotDecidedInTheDomain(root, true),
                        "ContextDecidingPolicy"),
                violation(
                        "use case stores command documents",
                        "storeddocuments",
                        (root, scope) -> ModularRules.domainServiceHoldsNoStoredDocuments(root),
                        "DocumentStoringServiceImpl"),
                violation(
                        "permission names know ports, use cases, DTOs or the core",
                        "policydeps",
                        (root, scope) -> ModularRules.policiesKnowOnlyThePrimitives(root),
                        "PortAwarePermissions",
                        "ServiceAwarePermissions",
                        "DtoAwarePermissions",
                        "CoreAwarePermissions"),
                violation(
                        "data access calls HTTP",
                        "dataaccessweb",
                        (root, scope) -> ModularRules.dataaccessHasNoWeb(root, true),
                        "CallingStore"),
                violation(
                        "row holds a domain type",
                        "entitycore",
                        (root, scope) -> ModularRules.persistedEntitiesNeverSeeTheCore(root, true),
                        "LeakyRow"),
                violation(
                        "class in a port package",
                        "classport",
                        (root, scope) -> ModularRules.portsAreOnlyInterfaces(root),
                        "ConcreteNotifier"),
                violation(
                        "input port without Impl",
                        "noimpl",
                        ModularRules::inputServicePortsHaveASeparateImpl,
                        "UnimplementedApplicationService"),
                violation(
                        "implementation not named Impl",
                        "implname",
                        ModularRules::inputServicePortsHaveASeparateImpl,
                        "NamedApplicationService"),
                violation(
                        "Impl inside the ports",
                        "implinports",
                        ModularRules::inputServicePortsHaveASeparateImpl,
                        "PortedApplicationService"),
                violation(
                        "adapter without a port",
                        "noport",
                        (root, scope) -> ModularRules.adaptersImplementPorts(root, true),
                        "PortlessStore"),
                violation(
                        "listener without an input port",
                        "deaflistener",
                        (root, scope) -> ModularRules.adaptersImplementPorts(root, true),
                        "DeafListener"),
                violation(
                        "output port without an adapter",
                        "orphanport",
                        (root, scope) -> ModularRules.outputPortsAreImplementedAndUsed(root, scope, true),
                        "OrphanNotifier has no implementation"),
                violation(
                        "output port that no use case needs",
                        "unusedport",
                        (root, scope) -> ModularRules.outputPortsAreImplementedAndUsed(root, scope, true),
                        "UnusedRepository is used by no use case"),
                violation(
                        "container implements a port",
                        "wiredport",
                        (root, scope) -> ModularRules.outputPortsAreImplementedAndUsed(root, scope, true),
                        "NotifierInContainer implements a port"),
                violation(
                        "container does the work",
                        "containerworks",
                        (root, scope) -> ModularRules.containerOnlyWires(root),
                        "WorkingConfiguration"),
                violation(
                        "application class outside the container",
                        "strayapplication",
                        (root, scope) -> ModularRules.onlyTheContainerStartsTheApplication(root),
                        "StrayApplication"),
                violation(
                        "entry point declares a bean",
                        "entrypoint",
                        (root, scope) -> ArchitectureRules.theEntryPointOnlyStarts(root + ".container"),
                        "declares repair"),
                violation(
                        "class in no semantic package",
                        "placement",
                        (root, scope) -> ModularRules.classesSitInSemanticPackages(root),
                        "RootedConcept",
                        "StrayFacade",
                        "UnplacedController",
                        "FlatStore",
                        "FlatClient",
                        "FlatMessage",
                        "StrayHelper",
                        "StrayUtility",
                        // A package that the standard does not name, or below one that it does.
                        "StrayPermissions",
                        "StoredDocument",
                        "StrayHandler",
                        "StrayInput",
                        "NestedStore",
                        "StrayAdvice",
                        "StrayEndpoint",
                        "NestedController",
                        "NestedRow",
                        "NestedOutbox",
                        // The outbox and the inbox of data access are flat: not aggregates.
                        "OutboxRow",
                        "StrayInboxAdapter",
                        "StrayRemote",
                        "StrayMessage"),
                violation(
                        "second class in application.metrics",
                        "metrics",
                        (root, scope) -> ModularRules.applicationMetricsHoldOnlyBacklogGauges(root, true),
                        "RequestGauges"),
                violation(
                        "remote client without a transaction check",
                        "unguarded",
                        (root, scope) -> ModularRules.remoteClientsRefuseOpenTransactions(root, true),
                        "UnguardedNotifier",
                        "UnguardedPublisher"),
                violation(
                        "ORM in a JDBC service",
                        "orm",
                        (root, scope) -> ArchitectureRules.persistenceFollowsTheRegistry(root, false),
                        "MappedRow"),
                violation(
                        "ORM in the domain of an ORM-first service",
                        "ormdomain",
                        (root, scope) -> ArchitectureRules.persistenceFollowsTheRegistry(root, true),
                        "MappedTally"),
                violation(
                        "ORM outside the persistence adapter of an ORM-first service",
                        "ormweb",
                        (root, scope) -> ArchitectureRules.persistenceFollowsTheRegistry(root, true),
                        "LeakedRow"),
                violation(
                        "package cycle",
                        "cycle",
                        (root, scope) -> ArchitectureRules.packagesAreFreeOfCycles(root),
                        "Chicken",
                        "Egg"),
                violation(
                        "service imports another service",
                        "crossservice",
                        (root, scope) -> ArchitectureRules.servicesDoNotImportEachOther(
                                root + ".alpha", List.of(root + ".alpha", root + ".beta")),
                        "Borrowing"),
                violation(
                        "routine scheduling restores and reads recovery statements",
                        "scheduling",
                        (root, scope) -> ArchitectureRules.routineSchedulingNeverReachesRecovery(root),
                        "RestoringWorker",
                        "UnfinishedOperationSchedule"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("violations")
    void everyModularRuleNamesItsControlledViolation(
            String name, String fixture, BiFunction<String, JavaClasses, ArchRule> rule, List<String> offenders) {
        String root = VIOLATIONS + fixture;
        JavaClasses classes = classesOf(root);

        EvaluationResult result = rule.apply(root, classes).evaluate(classes);

        assertThat(result.hasViolation()).as(name).isTrue();
        assertThat(result.getFailureReport().toString()).contains(offenders);
    }

    /** The placement rule names the packages of the standard and no broader ones. */
    @Test
    void theSemanticPackagesAreThoseOfTheStandardAndNoBroaderOnes() {
        String root = "r";

        assertThat(ModularRules.semanticPackages(root))
                .containsExactlyInAnyOrder(
                        "r.domain.core.entities",
                        "r.domain.core.valueobjects",
                        "r.domain.core.events",
                        "r.domain.core.exceptions",
                        "r.domain.core.services",
                        "r.domain.core.policies",
                        "r.domain.service.ports.input.service",
                        "r.domain.service.ports.input.message",
                        "r.domain.service.ports.output",
                        "r.domain.service.ports.output.message",
                        "r.domain.service.ports.dataaccess",
                        "r.domain.service.dto.command",
                        "r.domain.service.dto.query",
                        "r.domain.service.dto.response",
                        "r.domain.service.dto.message",
                        "r.domain.service.services",
                        "r.domain.service.handlers.command",
                        "r.domain.service.handlers.query",
                        "r.domain.service.handlers.message",
                        "r.domain.service.mappers",
                        "r.domain.service.saga",
                        "r.domain.service.outbox",
                        "r.domain.service.policies",
                        "r.application.rest.controllers",
                        "r.application.websocket",
                        "r.application.scheduling",
                        "r.application.exceptions.handlers",
                        "r.application.metrics",
                        "r.dataaccess.*.entities",
                        "r.dataaccess.*.repositories",
                        "r.dataaccess.*.mappers",
                        "r.dataaccess.*.adapters",
                        "r.dataaccess.outbox",
                        "r.dataaccess.inbox",
                        "r.integration.http",
                        "r.integration.grpc",
                        "r.integration.crypto",
                        "r.integration.clocks",
                        "r.integration.metrics",
                        "r.integration.guard",
                        "r.messaging.listeners",
                        "r.messaging.publishers",
                        "r.messaging.mappers",
                        "r.messaging.messages.inbound",
                        "r.messaging.messages.outbound",
                        "r.messaging.outbox.relay",
                        "r.container.configuration")
                .noneMatch(name -> name.endsWith(".."));
    }

    @Test
    void ormInThePersistenceAdapterIsAcceptedOnlyForAnOrmFirstService() {
        String root = MODULAR + "ormfirst";
        JavaClasses classes = classesOf(root);
        ArchitectureRules.persistenceFollowsTheRegistry(root, true).check(classes);
        assertThat(ArchitectureRules.persistenceFollowsTheRegistry(root, false)
                        .evaluate(classes)
                        .hasViolation())
                .isTrue();
    }

    @Test
    void everyModularRuleAcceptsACompliantService() {
        JavaClasses compliant = classesOf(COMPLIANT);
        // As Transactions, the one service that may have application.metrics; the E1 rules also as any other.
        ModularRules.all(COMPLIANT, ALL_KINDS, true, compliant).forEach(rule -> rule.check(compliant));
        ModularRules.domainServiceIsPure(COMPLIANT, false).check(compliant);
        ModularRules.admissionIsNotDecidedInTheDomain(COMPLIANT, false).check(compliant);
        List.of(
                        ArchitectureRules.persistenceFollowsTheRegistry(COMPLIANT, false),
                        ArchitectureRules.routineSchedulingNeverReachesRecovery(COMPLIANT),
                        ArchitectureRules.schedulersLiveInSchedulingPackages(COMPLIANT),
                        ArchitectureRules.fencedServicesWriteOnlyAdmitted(COMPLIANT),
                        ArchitectureRules.servicesDoNotImportEachOther(
                                COMPLIANT, List.of(COMPLIANT, MODULAR + "violations")))
                .forEach(rule -> rule.check(compliant));
    }

    /**
     * The compliant service passes the hardening rules for a reason: it holds a use case that sees the admitted
     * context, a read of the transaction state, permission names and a flat outbox and inbox, so that each rule
     * selects something and would name a violation.
     */
    @Test
    void theHardeningRulesAcceptACompliantServiceThatTheyActuallyInspect() {
        JavaClasses compliant = classesOf(COMPLIANT);
        String admitted = "com.ebenyra.common.application.ports.AdmittedContext";

        assertThat(ArchitectureRules.ADMISSION).contains(admitted);
        assertThat(compliant.stream()
                        .filter(type -> type.getPackageName().equals(COMPLIANT + ".domain.service.handlers.command"))
                        .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                        .map(dependency -> dependency.getTargetClass().getName()))
                .contains(admitted);
        assertThat(compliant.stream()
                        .flatMap(type -> type.getCodeUnitAccessesFromSelf().stream())
                        .filter(access -> access.getTargetOwner()
                                .getName()
                                .equals("org.springframework.transaction.support.TransactionSynchronizationManager"))
                        .map(access -> access.getName()))
                .containsExactly("isActualTransactionActive");
        assertThat(compliant.stream()
                        .map(type -> type.getPackageName())
                        .filter(name -> name.endsWith(".domain.service.policies")
                                || name.endsWith(".dataaccess.outbox")
                                || name.endsWith(".dataaccess.inbox")))
                .containsExactlyInAnyOrder(
                        COMPLIANT + ".domain.service.policies",
                        COMPLIANT + ".dataaccess.outbox",
                        COMPLIANT + ".dataaccess.inbox");
        ArchitectureRules.fencedServicesOpenNoTransactionAndDoNotReflect(COMPLIANT)
                .check(compliant);
        ArchitectureRules.fencedServicesWriteOnlyAdmitted(COMPLIANT).check(compliant);
        ModularRules.admissionIsNotDecidedInTheDomain(COMPLIANT, false).check(compliant);
        ModularRules.domainServiceHoldsNoStoredDocuments(COMPLIANT).check(compliant);
        ModularRules.policiesKnowOnlyThePrimitives(COMPLIANT).check(compliant);
        ModularRules.classesSitInSemanticPackages(COMPLIANT).check(compliant);
    }

    /** The allowed entry points are the whole signatures of the interface, so a new overload is not one of them. */
    @Test
    void theAllowedUnitOfWorkEntryPointsAreExactlyTheAdmittedAndReadOnlyOnesOfTheInterface() {
        Set<String> declared = java.util.Arrays.stream(
                        com.ebenyra.common.application.ports.UnitOfWork.class.getMethods())
                .map(method -> method.getName()
                        + "("
                        + java.util.Arrays.stream(method.getParameterTypes())
                                .map(Class::getName)
                                .collect(java.util.stream.Collectors.joining(","))
                        + ")")
                .collect(java.util.stream.Collectors.toSet());

        assertThat(declared).containsAll(ArchitectureRules.ADMITTED_OR_READ_ONLY_ENTRY_POINTS);
        assertThat(declared)
                .filteredOn(signature -> !ArchitectureRules.ADMITTED_OR_READ_ONLY_ENTRY_POINTS.contains(signature))
                .containsExactlyInAnyOrder(
                        "required(java.util.function.Function)",
                        "run(java.lang.Runnable)",
                        "call(java.util.function.Supplier)");
    }

    /** E1: what is refused elsewhere is permitted to Transactions, and ORM to the adapter of an ORM-first service. */
    @Test
    void theRecordedExceptionsAreAccepted() {
        for (String fixture : List.of("servicetrust", "verifierservice")) {
            String root = VIOLATIONS + fixture;
            ModularRules.domainServiceIsPure(root, true).check(classesOf(root));
            ModularRules.admissionIsNotDecidedInTheDomain(root, true).check(classesOf(root));
        }
        ArchitectureRules.persistenceFollowsTheRegistry(VIOLATIONS + "orm", true)
                .check(classesOf(VIOLATIONS + "orm"));
    }

    /** A rule over a module that the service has must select something; over an absent optional one it may not. */
    @Test
    void aRuleSelectsNothingOnlyForAnAbsentOptionalModule() {
        JavaClasses noAdapters = classesOf(VIOLATIONS + "noimpl");
        String root = VIOLATIONS + "noimpl";
        ModularRules.applicationUsesOnlyInputPortsAndDtos(root, false).check(noAdapters);
        ModularRules.outboundAdaptersAreIndependent(root, false).check(noAdapters);
        ModularRules.outboundAdaptersSeeOnlyContracts(root, false).check(noAdapters);
        ModularRules.dataaccessHasNoWeb(root, false).check(noAdapters);
        ModularRules.adapterSlicesAreIndependent(root, false).check(noAdapters);
        ModularRules.messagingHasNoRemoteClient(root, false).check(noAdapters);
        ModularRules.persistedEntitiesNeverSeeTheCore(root, false).check(noAdapters);
        ModularRules.adaptersImplementPorts(root, false).check(noAdapters);
        ModularRules.outputPortsAreImplementedAndUsed(root, noAdapters, false).check(noAdapters);
        ModularRules.remoteClientsRefuseOpenTransactions(root, false).check(noAdapters);
        ModularRules.adaptersBeyondDataaccessUseNoDatabase(root, false).check(noAdapters);

        List.of(
                        ModularRules.coreIsPure(root),
                        ModularRules.applicationUsesOnlyInputPortsAndDtos(root, true),
                        ModularRules.outboundAdaptersAreIndependent(root, true),
                        ModularRules.dataaccessHasNoWeb(root, true),
                        ModularRules.adapterSlicesAreIndependent(root, true),
                        ModularRules.messagingHasNoRemoteClient(root, true),
                        ModularRules.persistedEntitiesNeverSeeTheCore(root, true),
                        ModularRules.adaptersImplementPorts(root, true),
                        ModularRules.outputPortsAreImplementedAndUsed(root, noAdapters, true),
                        ModularRules.containerOnlyWires(root),
                        ModularRules.onlyTheContainerStartsTheApplication(root),
                        ModularRules.remoteClientsRefuseOpenTransactions(root, true),
                        ModularRules.adaptersBeyondDataaccessUseNoDatabase(root, true))
                .forEach(rule -> assertThatThrownBy(() -> rule.check(noAdapters))
                        .as(rule.getDescription())
                        .isInstanceOf(AssertionError.class)
                        .hasMessageContaining("failed to check any classes"));
    }
}
