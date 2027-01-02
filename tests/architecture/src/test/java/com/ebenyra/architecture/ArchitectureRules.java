package com.ebenyra.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The rules of ADR-018. Each takes the package it applies to, so that the same rule object runs
 * against production code and against the controlled violations that prove it can fail.
 */
final class ArchitectureRules {

    /** Parts of the JDK through which a decision could reach files, reflection or the machine. */
    static final String[] JDK_ESCAPES = {
        "java.io..",
        "java.nio..",
        "java.lang.reflect..",
        "java.lang.invoke..",
        "java.lang.foreign..",
        "java.util.prefs.."
    };

    /** Parts of the JDK that are infrastructure. */
    static final String[] JDK_INFRASTRUCTURE = {"java.sql..", "java.net..", "java.rmi.."};

    /** The technical ports of the shared core. A decision never needs them. */
    static final List<String> TECHNICAL_PORTS = List.of(
            "com.ebenyra.common.application.ports.UnitOfWork",
            "com.ebenyra.common.application.ports.OutboxWriter",
            "com.ebenyra.common.application.ports.IdempotentCommands",
            "com.ebenyra.common.application.ports.AdmissionGate",
            "com.ebenyra.common.application.ports.AdmissionMode");

    /** What decides whether a command is admitted. The domain never sees any of it. */
    static final List<String> ADMISSION = List.of(
            "com.ebenyra.common.application.ports.AdmissionGate",
            "com.ebenyra.common.application.ports.AdmissionMode",
            "com.ebenyra.common.application.ports.AdmittedContext",
            "com.ebenyra.infrastructure.recoveryadmission.FenceLease",
            "com.ebenyra.infrastructure.recoveryadmission.GateView",
            "com.ebenyra.infrastructure.recoveryadmission.LeaseSource",
            "com.ebenyra.common.recoverytrust.ReopeningVerifier",
            "com.ebenyra.common.recoverytrust.LiftVerifier",
            "com.ebenyra.infrastructure.recoveryadmission.FenceMonitor",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcAdmissionGate",
            "com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator");

    /** The types through which a class calls another system. */
    static final List<String> REMOTE_CLIENTS = List.of(
            "org.springframework.web.client.RestClient",
            "org.springframework.web.client.RestTemplate",
            "org.springframework.web.reactive.function.client.WebClient",
            "java.net.http.HttpClient",
            "java.net.Socket",
            "org.apache.kafka.clients.producer.KafkaProducer");

    /** The shared classes that carry out persistence, publication and transactions. */
    static final List<String> SHARED_MECHANISMS = List.of(
            "com.ebenyra.infrastructure.outbox.Outbox",
            "com.ebenyra.infrastructure.outbox.Inbox",
            "com.ebenyra.infrastructure.dataaccess.CommandReceipts",
            "com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork",
            "com.ebenyra.infrastructure.recoveryadmission.FenceMonitor",
            "com.ebenyra.infrastructure.recoveryadmission.HttpFenceLeaseClient",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcAdmissionGate",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcGateView",
            "com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator");

    /** Libraries through which a class queries, transacts or calls a remote system. */
    static final String[] IO_LIBRARIES = {
        "java.sql..",
        "javax.sql..",
        "java.net.http..",
        "jakarta.persistence..",
        "org.springframework.data..",
        "org.springframework.jdbc..",
        "org.springframework.transaction..",
        "org.springframework.dao..",
        "org.springframework.web.client..",
        "org.springframework.web.reactive.function.client.."
    };

    /** An inbound consumer needs these, so only the composition root is refused them. */
    private static final String[] MESSAGING_LIBRARIES = {
        "jakarta.jms..",
        "org.apache.kafka..",
        "org.springframework.amqp..",
        "org.springframework.jms..",
        "org.springframework.kafka..",
        "org.springframework.messaging.."
    };

    /** In the package or below it. A longer name that only shares the beginning is another package. */
    static boolean within(JavaClass type, String root) {
        return type.getPackageName().equals(root) || type.getPackageName().startsWith(root + ".");
    }

    /** The named types and the types nested in them. */
    static DescribedPredicate<JavaClass> anyOf(String description, List<String> names) {
        return DescribedPredicate.describe(description, target -> {
            String name = target.getBaseComponentType().getName();
            return names.stream().anyMatch(listed -> name.equals(listed) || name.startsWith(listed + "$"));
        });
    }

    /** Vocabulary of business domains. Shared code may not declare a type that carries it. */
    private static final Pattern BUSINESS_NAME = Pattern.compile(
            ".*(Wallet|Ledger|Journal|Hold|Reservation|Payment|Payout|Payoff|Wager|Ticket|Settlement|Deposit"
                    + "|Withdraw|Freeze|Reconcil|Saga|Money(Operation|Intent)|Balance|Account|Player|Odds|Bonus"
                    + "|Limit|Kyc|Cashier|Casino|Market|Bet(?![a-z])).*");

    private ArchitectureRules() {}

    static DescribedPredicate<JavaClass> allowed(String description, String... packages) {
        DescribedPredicate<JavaClass> listed = JavaClass.Predicates.resideInAnyPackage(packages);
        DescribedPredicate<JavaClass> jdk = JavaClass.Predicates.resideInAPackage("java..");
        DescribedPredicate<JavaClass> jdkInfrastructure = JavaClass.Predicates.resideInAnyPackage(JDK_INFRASTRUCTURE);
        return DescribedPredicate.describe(description, target -> {
            JavaClass type = target.getBaseComponentType();
            return type.isPrimitive() || listed.test(type) || (jdk.test(type) && !jdkInfrastructure.test(type));
        });
    }

    /** Domain: no application, adapter, framework, persistence, messaging, files, network or HTTP. */
    static ArchRule domainIsPure(String service) {
        DescribedPredicate<JavaClass> shared = allowed(
                "are plain Java, shared primitives or the own domain", "com.ebenyra.common..", service + ".domain..");
        DescribedPredicate<JavaClass> forbidden =
                JavaClass.Predicates.resideInAnyPackage(JDK_ESCAPES).or(anyOf("are technical ports", TECHNICAL_PORTS));
        return classes()
                .that()
                .resideInAPackage(service + ".domain..")
                .should()
                .onlyDependOnClassesThat(DescribedPredicate.describe(
                        shared.getDescription(),
                        (JavaClass target) -> shared.test(target) && !forbidden.test(target.getBaseComponentType())))
                .as("the domain of " + service + " depends on no outer layer or framework");
    }

    /** Application: no adapter, framework, file or reflection API. A logging facade is allowed. */
    static ArchRule applicationDependsOnNoAdapterOrFramework(String service) {
        DescribedPredicate<JavaClass> listed = allowed(
                "are plain Java, shared primitives, logging, domain or application",
                "com.ebenyra.common..",
                "org.slf4j..",
                service + ".domain..",
                service + ".application..");
        DescribedPredicate<JavaClass> escapes = JavaClass.Predicates.resideInAnyPackage(JDK_ESCAPES);
        return classes()
                .that()
                .resideInAPackage(service + ".application..")
                .should()
                .onlyDependOnClassesThat(DescribedPredicate.describe(
                        listed.getDescription(),
                        (JavaClass target) -> listed.test(target) && !escapes.test(target.getBaseComponentType())))
                .as("the application layer of " + service + " depends on no concrete adapter or framework");
    }

    /** Where scheduled work may live, in the package and in the modular layout. */
    static String[] schedulingPackages(String service) {
        return new String[] {
            service + ".application.schedule..",
            service + ".application.scheduling..",
            service + ".adapter.in.schedule..",
            service + ".adapter.in.scheduling..",
            service + ".domain.service..schedule..",
            service + ".domain.service..scheduling..",
            service + ".messaging.outbox.relay.."
        };
    }

    /**
     * Saga retry of unfinished pending operations is ordinary processing although its name says recovery (spec 008,
     * D008-6). These are the only types that the scheduling rule lets through although their name says recovery: the
     * input port and its implementation.
     */
    static final Set<String> ORDINARY_SAGA_RETRY = Set.of(
            "com.ebenyra.transactions.domain.service.ports.input.service.SagaRecoveryService",
            "com.ebenyra.transactions.domain.service.services.SagaRecoveryServiceImpl");

    private static final String UNIT_OF_WORK = "com.ebenyra.common.application.ports.UnitOfWork";

    /** The configuration that puts a service behind the recovery fence, where its database refuses other writes. */
    static final String FENCE_CONFIGURATION = "com.ebenyra.infrastructure.recoveryadmission.FenceConfiguration";

    static boolean importsTheFence(String service, JavaClasses scope) {
        return scope.stream()
                .filter(type -> within(type, service))
                .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(FENCE_CONFIGURATION));
    }

    /**
     * The entry points of {@code UnitOfWork} that a fenced service may use, each by its full signature (name and
     * parameter types): the admitted writes ({@code admitted}, {@code admittedWith}, {@code admittedCall},
     * {@code admittedRun}) and the read-only ones ({@code readOnly}, {@code snapshot}), which write nothing. Every other
     * method of the interface is refused, so that {@code required}, {@code run} and {@code call}, which open a writing
     * transaction without admission, any entry point added later and any overload of an allowed name that opens one
     * (an {@code admitted} without the mode, say) cannot be used unadmitted. The comparison is on the interface, which
     * sees direct calls and method references alike.
     */
    static final Set<String> ADMITTED_OR_READ_ONLY_ENTRY_POINTS = Set.of(
            "admitted(com.ebenyra.common.application.ports.AdmissionMode,java.util.function.Function)",
            "admittedWith(com.ebenyra.common.application.ports.AdmissionMode,java.util.function.Function)",
            "admittedCall(com.ebenyra.common.application.ports.AdmissionMode,java.util.function.Supplier)",
            "admittedRun(com.ebenyra.common.application.ports.AdmissionMode,java.lang.Runnable)",
            "readOnly(java.util.function.Supplier)",
            "snapshot(java.util.function.Supplier)");

    /** The name and the parameter types of the method that an access targets. */
    private static String signature(JavaCodeUnitAccess<?> access) {
        return access.getName()
                + "("
                + access.getTarget().getRawParameterTypes().stream()
                        .map(JavaClass::getName)
                        .collect(java.util.stream.Collectors.joining(","))
                + ")";
    }

    /**
     * A fenced service writes only through {@code admitted*}. The rule refuses every unadmitted writing entry point of
     * {@code UnitOfWork}: {@code required}, {@code run} and {@code call}, by direct call or by method reference, and
     * any other method or overload that the interface may gain, with no exception for any service. {@code readOnly} and
     * {@code snapshot} open read-only transactions and stay allowed.
     */
    static ArchRule fencedServicesWriteOnlyAdmitted(String service) {
        ArchCondition<JavaClass> writeAdmitted =
                new ArchCondition<>(
                        "not open a writing transaction without admission (only admitted, admittedWith, admittedCall,"
                                + " admittedRun, readOnly and snapshot of UnitOfWork, by their signatures, are allowed)") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        type.getCodeUnitAccessesFromSelf().stream()
                                .filter(access -> access.getTargetOwner().isAssignableTo(UNIT_OF_WORK))
                                .filter(access -> !ADMITTED_OR_READ_ONLY_ENTRY_POINTS.contains(signature(access)))
                                .filter(access ->
                                        !access.getTargetOwner().getName().equals("java.lang.Object"))
                                .filter(access -> !OBJECT_METHODS.contains(access.getName()))
                                .forEach(access ->
                                        events.add(SimpleConditionEvent.violated(type, access.getDescription())));
                    }
                };
        return classes()
                .that()
                .resideInAPackage(service + "..")
                .should(writeAdmitted)
                .as("the fenced service " + service
                        + " opens a writing transaction only under admission (read-only entry points are allowed)");
    }

    private static final String RECOVERY_PORTS = "com.ebenyra.transactions.domain.service.ports.dataaccess.";
    private static final String BOUND_RECOVERY_WRITE =
            "com.ebenyra.transactions.domain.service.saga.BoundRecoveryWrite";
    private static final Set<String> RESTORE_WRITES =
            Set.of("recordStep", "recordPass", "recordOperation", "raise", "resolve", "supersedeUnfinished");
    private static final Set<String> READ_ONLY_TRANSACTIONS =
            Set.of("readOnly(java.util.function.Supplier)", "snapshot(java.util.function.Supplier)");

    /** Select the domain-service callers of the quarantine and restore record mutators. */
    static boolean writesRecoveryRecords(JavaClass type, String root) {
        return within(type, root)
                && type.getCodeUnitAccessesFromSelf().stream()
                        .anyMatch(access -> (access.getTargetOwner().isAssignableTo(RECOVERY_PORTS + "Quarantines")
                                        && access.getName().equals("add"))
                                || (access.getTargetOwner().isAssignableTo(RECOVERY_PORTS + "RestoreRecords")
                                        && RESTORE_WRITES.contains(access.getName())));
    }

    /**
     * These writers must route their writing transactions through the context-checking boundary. This is a structural
     * regression guard, not a data-flow proof: the race tests prove that each real write refuses the stale context.
     */
    static ArchRule recoveryRecordsUseBoundAdmission(String root) {
        ArchCondition<JavaClass> bound = new ArchCondition<>("write through BoundRecoveryWrite.admitted only") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                var accesses = type.getCodeUnitAccessesFromSelf();
                boolean usesBoundary = accesses.stream()
                        .anyMatch(access -> access.getTargetOwner().getName().equals(BOUND_RECOVERY_WRITE)
                                && signature(access)
                                        .equals("admitted(com.ebenyra.common.application.ports.UnitOfWork,"
                                                + "com.ebenyra.common.application.ports.AdmissionMode,java.util.UUID,long,"
                                                + "java.util.function.Supplier)"));
                if (!usesBoundary) {
                    events.add(
                            SimpleConditionEvent.violated(type, type.getName() + " has no bound recovery admission"));
                }
                accesses.stream()
                        .filter(access -> access.getTargetOwner().isAssignableTo(UNIT_OF_WORK))
                        .filter(access -> !READ_ONLY_TRANSACTIONS.contains(signature(access)))
                        .filter(access -> !OBJECT_METHODS.contains(access.getName()))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(type, access.getDescription())));
            }
        };
        return classes()
                .that(DescribedPredicate.describe(
                        "write quarantine or restore records", type -> writesRecoveryRecords(type, root)))
                .should(bound)
                .as("quarantine and restore record writers use the incident-and-epoch-bound transaction boundary");
    }

    private static final String TRANSACTION_SYNCHRONIZATION =
            "org.springframework.transaction.support.TransactionSynchronizationManager";

    /**
     * A fenced service neither starts, joins nor manages a transaction itself, and does not reflect: the shared
     * infrastructure, which this rule does not select, owns both. Using {@code TransactionTemplate},
     * {@code PlatformTransactionManager}, {@code @Transactional} or anything else of {@code org.springframework.transaction}
     * would open a writing transaction that no admission covers, and {@code java.lang.reflect} could reach what the
     * other rules refuse by name. The one allowed use is the read of {@code isActualTransactionActive} on
     * {@code TransactionSynchronizationManager}, with which a remote client refuses to run inside a transaction.
     */
    static ArchRule fencedServicesOpenNoTransactionAndDoNotReflect(String service) {
        DescribedPredicate<JavaClass> forbidden =
                JavaClass.Predicates.resideInAnyPackage("org.springframework.transaction..", "java.lang.reflect..");
        ArchCondition<JavaClass> useNeither =
                new ArchCondition<>("not use org.springframework.transaction or java.lang.reflect (only the read of"
                        + " TransactionSynchronizationManager.isActualTransactionActive is allowed)") {
                    @Override
                    public void check(JavaClass type, ConditionEvents events) {
                        type.getDirectDependenciesFromSelf().stream()
                                .filter(dependency -> {
                                    JavaClass target =
                                            dependency.getTargetClass().getBaseComponentType();
                                    return forbidden.test(target)
                                            && !TRANSACTION_SYNCHRONIZATION.equals(target.getName());
                                })
                                .forEach(dependency ->
                                        events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
                        type.getCodeUnitAccessesFromSelf().stream()
                                .filter(access -> TRANSACTION_SYNCHRONIZATION.equals(
                                        access.getTargetOwner().getName()))
                                .filter(access -> !"isActualTransactionActive".equals(access.getName()))
                                .forEach(access ->
                                        events.add(SimpleConditionEvent.violated(type, access.getDescription())));
                    }
                };
        return classes()
                .that()
                .resideInAPackage(service + "..")
                .should(useNeither)
                .as("the fenced service " + service + " opens no transaction of its own and does not reflect");
    }

    private static final Set<String> OBJECT_METHODS = Set.of("toString", "hashCode", "equals", "getClass", "<init>");

    /**
     * Routine scheduling is not incident recovery. What runs on a schedule may not depend on anything of recovery: the
     * evidence channel to the control plane, run tickets, reassertion, restore, quarantine, lift, reopening,
     * compensation, the resolution of unfinished operations, or the signed statements of recovery. It may call the
     * ordinary use case, whose writes the fence and the database admit as for anyone. A service without a scheduler has
     * nothing to select; that a scheduler cannot sit elsewhere is {@link #schedulersLiveInSchedulingPackages}.
     */
    static ArchRule routineSchedulingNeverReachesRecovery(String service) {
        return routineSchedulingNeverReachesRecovery(service, ORDINARY_SAGA_RETRY);
    }

    /** The same rule with the exempted types named by a fixture, which cannot live in the transactions packages. */
    static ArchRule routineSchedulingNeverReachesRecovery(String service, Set<String> ordinaryRetry) {
        Pattern recovery = Pattern.compile(
                ".*(Recovery|Reopen|Lift|Quarantine|Compensat|Reassert|Restore|Ticket|Evidence|Unfinished).*");
        DescribedPredicate<JavaClass> recoveryCode =
                DescribedPredicate.describe("are code of incident recovery", target -> {
                    JavaClass type = target.getBaseComponentType();
                    return within(type, "com.ebenyra.common.recoverytrust")
                            || (!ordinaryRetry.contains(type.getName())
                                    && recovery.matcher(type.getSimpleName()).matches());
                });
        return noClasses()
                .that()
                .resideInAnyPackage(schedulingPackages(service))
                .should()
                .dependOnClassesThat(recoveryCode)
                .allowEmptyShould(true)
                .as("routine scheduling of " + service + " never reaches incident recovery");
    }

    /** A scheduler outside the scheduling packages would escape the rule above. */
    static ArchRule schedulersLiveInSchedulingPackages(String service) {
        ArchCondition<JavaClass> scheduleThere = new ArchCondition<>("schedule only in a scheduling package") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean there = JavaClass.Predicates.resideInAnyPackage(schedulingPackages(service))
                        .test(type);
                if (!there && schedules(type)) {
                    events.add(SimpleConditionEvent.violated(
                            type, type.getName() + " schedules work outside a scheduling package"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(service + "..")
                .should(scheduleThere)
                .as("work of " + service + " is scheduled only in scheduling packages");
    }

    static boolean schedules(JavaClass type) {
        boolean annotated = type.getMethods().stream()
                .anyMatch(method -> Stream.of(
                                "org.springframework.scheduling.annotation.Scheduled",
                                "org.springframework.scheduling.annotation.Schedules")
                        .anyMatch(scheduled ->
                                method.isAnnotatedWith(scheduled) || method.isMetaAnnotatedWith(scheduled)));
        return annotated
                || Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream())
                        .anyMatch(access -> {
                            JavaClass owner = access.getTargetOwner();
                            return (access.getName().startsWith("schedule")
                                            && (owner.isAssignableTo("java.util.concurrent.ScheduledExecutorService")
                                                    || owner.isAssignableTo(
                                                            "org.springframework.scheduling.TaskScheduler")
                                                    || owner.isAssignableTo("java.util.Timer")))
                                    || owner.isAssignableTo(
                                            "org.springframework.scheduling.config.ScheduledTaskRegistrar");
                        });
    }

    /**
     * No business logic in controllers or workers, as far as structure can show it: they cannot
     * query, open a transaction, publish a fact or call an outbound port. Review covers the rest.
     */
    static ArchRule inboundAdaptersOnlyCallUseCases(String service) {
        DescribedPredicate<JavaClass> reachesPastTheUseCase = JavaClass.Predicates.resideInAnyPackage(
                        service + ".adapter.out..", service + ".application.port..")
                .or(JavaClass.Predicates.resideInAnyPackage(IO_LIBRARIES))
                .or(anyOf("are technical ports", TECHNICAL_PORTS))
                .or(anyOf("are shared persistence or transaction mechanisms", SHARED_MECHANISMS));
        return noClasses()
                .that()
                .resideInAPackage(service + ".adapter.in..")
                .should()
                .dependOnClassesThat(reachesPastTheUseCase)
                .as("inbound adapters of " + service + " only call use cases");
    }

    static ArchRule adapterKindsAreIndependent(String service) {
        return slices().matching(service + ".adapter.(*).(*)..")
                .should()
                .notDependOnEachOther()
                .as("adapters of " + service + " do not depend on each other");
    }

    static ArchRule onlyTheCompositionRootNamesAdapters(String service) {
        return noClasses()
                .that()
                .resideInAnyPackage(service + ".domain..", service + ".application..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(service + ".adapter..", service + ".config..")
                .as("only the composition root of " + service + " names adapters");
    }

    static ArchRule outboundAdaptersImplementPorts(String service) {
        ArchCondition<JavaClass> implementAPort = new ArchCondition<>("implement a declared port") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean implementsPort = type.getAllRawInterfaces().stream()
                        .anyMatch(port -> within(port, service + ".application.port")
                                || TECHNICAL_PORTS.contains(port.getName()));
                if (!implementsPort) {
                    events.add(SimpleConditionEvent.violated(type, type.getName() + " implements no port"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(service + ".adapter.out..")
                .and()
                .areTopLevelClasses()
                .and()
                .areNotInterfaces()
                .and()
                .areNotEnums()
                .and()
                .areNotAssignableTo(Throwable.class)
                .should(implementAPort)
                .as("outbound adapters of " + service + " implement declared ports");
    }

    /** A port that no adapter implements, or no use case needs, is a layer that exists only on paper. */
    static ArchRule declaredPortsAreImplemented(String service, JavaClasses scope) {
        ArchCondition<JavaClass> beRealBoundaries = new ArchCondition<>("be implemented and used") {
            @Override
            public void check(JavaClass port, ConditionEvents events) {
                boolean implemented = scope.stream()
                        .filter(type -> within(type, service + ".adapter.out"))
                        .filter(type ->
                                !type.isInterface() && !type.getModifiers().contains(JavaModifier.ABSTRACT))
                        .anyMatch(type -> implementsByName(type, port));
                if (!implemented) {
                    events.add(SimpleConditionEvent.violated(
                            port, port.getName() + " has no implementation in an outbound adapter"));
                }
                scope.stream()
                        .filter(type -> within(type, service + ".config"))
                        .filter(type -> implementsByName(type, port))
                        .forEach(type -> events.add(SimpleConditionEvent.violated(
                                type, type.getName() + " implements a port in the composition root")));
                boolean used = port.getDirectDependenciesToSelf().stream()
                        .map(dependency -> dependency.getOriginClass())
                        .anyMatch(origin -> within(origin, service + ".application")
                                && !within(origin, service + ".application.port"));
                if (!used) {
                    events.add(SimpleConditionEvent.violated(port, port.getName() + " is used by no use case"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(service + ".application.port..")
                .and()
                .areInterfaces()
                // A type nested in a port is part of that port's signature, not a boundary of its own.
                .and()
                .areTopLevelClasses()
                .and(DescribedPredicate.describe(
                        "are not sealed result types",
                        (JavaClass type) -> !type.reflect().isSealed()))
                .should(beRealBoundaries)
                .as("every port of " + service + " is implemented by an outbound adapter and used");
    }

    /** Compared by name: the scope may come from another import than the checked classes. */
    private static boolean implementsByName(JavaClass type, JavaClass port) {
        return type.getAllRawInterfaces().stream()
                .anyMatch(candidate -> candidate.getName().equals(port.getName()));
    }

    /**
     * The composition root wires. It may construct adapters and mechanisms, but it queries nothing,
     * opens no transaction, publishes nothing and calls no remote system.
     */
    static ArchRule theCompositionRootOnlyWires(String service) {
        return onlyWires(
                        service + ".config..",
                        service + ".domain..",
                        service + ".application..",
                        service + ".adapter..")
                .allowEmptyShould(true)
                .as("the composition root of " + service + " only wires");
    }

    static ArchRule onlyWires(String wiringPackage, String... service) {
        DescribedPredicate<JavaClass> working = JavaClass.Predicates.resideInAnyPackage(IO_LIBRARIES)
                .or(JavaClass.Predicates.resideInAnyPackage(MESSAGING_LIBRARIES))
                .or(anyOf("are technical ports", TECHNICAL_PORTS))
                .or(anyOf("are shared mechanisms", SHARED_MECHANISMS));
        // A URI or an address is a value. Every other java.net type can reach the network.
        DescribedPredicate<JavaClass> network = DescribedPredicate.describe(
                "reach the network",
                target -> target.getPackageName().equals("java.net")
                        && !List.of("java.net.URI", "java.net.URISyntaxException")
                                .contains(target.getName()));
        // Constructing a use case or an adapter is wiring. Calling one is doing its work.
        DescribedPredicate<JavaClass> theServiceItself = JavaClass.Predicates.resideInAnyPackage(service);
        ArchCondition<JavaClass> onlyWire = new ArchCondition<>("only wire") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream())
                        .filter(access ->
                                working.or(network).or(theServiceItself).test(access.getTargetOwner()))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(type, access.getDescription())));
                Stream.concat(
                                type.getConstructorCallsFromSelf().stream(),
                                type.getConstructorReferencesFromSelf().stream())
                        .filter(access -> network.test(access.getTargetOwner()))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(type, access.getDescription())));
            }
        };
        return classes().that().resideInAPackage(wiringPackage).should(onlyWire);
    }

    /** Nothing may sit outside the layout, where no layer rule would see it. */
    static ArchRule everyClassBelongsToALayer(String service) {
        return classes()
                .that()
                .resideInAPackage(service + "..")
                .and()
                .areNotAnnotatedWith("org.springframework.boot.autoconfigure.SpringBootApplication")
                .should()
                .resideInAnyPackage(
                        service + ".domain..",
                        service + ".application..",
                        service + ".adapter.in.*..",
                        service + ".adapter.out.*..",
                        service + ".config..")
                .as("every class of " + service + " belongs to a layer");
    }

    /** No class may sit where no service or shared library, and so no rule, claims it. */
    static ArchRule everyClassHasAnOwner(String root, List<String> owners) {
        return classes()
                .that()
                .resideInAPackage(root + "..")
                .should()
                .resideInAnyPackage(owners.stream().map(owner -> owner + "..").toArray(String[]::new))
                .as("every class under " + root + " belongs to a registered service or shared library");
    }

    /**
     * The entry point is the one class outside the layers. It starts the application and does nothing
     * else: it is also a configuration class, so anything it declared would escape every layer rule.
     */
    static ArchRule theEntryPointOnlyStarts(String service) {
        DescribedPredicate<JavaClass> starting = JavaClass.Predicates.resideInAnyPackage(
                "java.lang",
                "org.springframework.boot",
                "org.springframework.boot.autoconfigure",
                "org.springframework.boot.builder",
                "org.springframework.boot.context.properties",
                "org.springframework.scheduling.annotation");
        ArchCondition<JavaClass> onlyStart = new ArchCondition<>("only start the application") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                type.getMethods().stream()
                        .filter(method -> !List.of("main", "builder").contains(method.getName()))
                        .forEach(method -> events.add(
                                SimpleConditionEvent.violated(type, type.getName() + " declares " + method.getName())));
                type.getDirectDependenciesFromSelf().stream()
                        .map(dependency -> dependency.getTargetClass().getBaseComponentType())
                        .filter(target ->
                                !target.isPrimitive() && !target.getName().equals(type.getName()))
                        .filter(target -> !starting.test(target))
                        // A default of the @SpringBootApplication annotation, not a use of it.
                        .filter(target ->
                                !target.getName().equals("org.springframework.beans.factory.support.BeanNameGenerator"))
                        .distinct()
                        .forEach(target -> events.add(SimpleConditionEvent.violated(
                                type, type.getName() + " depends on " + target.getName())));
            }
        };
        return classes()
                .that()
                .resideInAPackage(service)
                .should(onlyStart)
                .as("the entry point of " + service + " only starts it");
    }

    /**
     * An adapter that calls another system checks that no database transaction is open (ADR-002). The
     * runtime check does the refusing; this rule makes sure that a new adapter has one.
     */
    static ArchRule remoteAdaptersRefuseOpenTransactions(String service) {
        return refusesOpenTransactions(service + ".adapter.out..")
                .as("remote adapters of " + service + " refuse to run inside a transaction");
    }

    static ArchRule refusesOpenTransactions(String... packages) {
        DescribedPredicate<JavaClass> remoteClient = anyOf("are remote clients", REMOTE_CLIENTS);
        ArchCondition<JavaClass> checkTheTransaction = new ArchCondition<>("check for an open transaction") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean calls = type.getDirectDependenciesFromSelf().stream()
                        .anyMatch(dependency -> remoteClient.test(dependency.getTargetClass()));
                boolean checks = type.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> call.getName().equals("isActualTransactionActive")
                                && call.getTargetOwner()
                                        .getName()
                                        .equals("org.springframework.transaction.support."
                                                + "TransactionSynchronizationManager"));
                if (calls && !checks) {
                    events.add(SimpleConditionEvent.violated(
                            type, type.getName() + " calls a remote system without refusing an open transaction"));
                }
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(packages)
                .and()
                .areTopLevelClasses()
                .should(checkTheTransaction);
    }

    /**
     * A shared mechanism that calls another system refuses to run inside a transaction, as the
     * adapters of a service do. It applies to the classes of the shared package itself, not to the
     * framework-free core, and it looks at the calls that are made, so that configuring a client does
     * not count as using one.
     */
    static ArchRule sharedRemoteMechanismsRefuseOpenTransactions(String shared) {
        ArchCondition<JavaClass> checkTheTransaction = new ArchCondition<>("check for an open transaction") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean calls = type.getMethodCallsFromSelf().stream()
                        .anyMatch(call ->
                                REMOTE_CLIENTS.contains(call.getTargetOwner().getName()));
                boolean checks = type.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> call.getName().equals("isActualTransactionActive")
                                && call.getTargetOwner()
                                        .getName()
                                        .equals("org.springframework.transaction.support."
                                                + "TransactionSynchronizationManager"));
                if (calls && !checks) {
                    events.add(SimpleConditionEvent.violated(
                            type, type.getName() + " calls a remote system without refusing an open transaction"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(shared)
                .and()
                .areTopLevelClasses()
                .should(checkTheTransaction)
                .as("shared remote mechanisms in " + shared + " refuse to run inside a transaction");
    }

    /**
     * Whether a command is admitted is decided by the fence and the application layer, never by a rule
     * of the domain: the domain depends on no part of it.
     */
    static ArchRule admissionIsNotDecidedInTheDomain(String service) {
        return noClasses()
                .that()
                .resideInAPackage(service + ".domain..")
                .should()
                .dependOnClassesThat(anyOf("take part in admission", ADMISSION))
                .as("the domain of " + service + " does not decide admission");
    }

    static ArchRule servicesDoNotImportEachOther(String service, List<String> allServices) {
        String[] others = allServices.stream()
                .filter(other -> !other.equals(service))
                .map(other -> other + "..")
                .toArray(String[]::new);
        return noClasses()
                .that()
                .resideInAPackage(service + "..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(others)
                .as(service + " imports no other service");
    }

    static ArchRule packagesAreFreeOfCycles(String root) {
        return slices().matching(root + ".(**)")
                .should()
                .beFreeOfCycles()
                .as("packages under " + root + " have no cycle");
    }

    static ArchRule isFrameworkFree(String library, String... allowedLibraries) {
        String[] packages = Arrays.copyOf(allowedLibraries, allowedLibraries.length + 1);
        packages[allowedLibraries.length] = library + "..";
        return classes()
                .that()
                .resideInAPackage(library + "..")
                .should()
                .onlyDependOnClassesThat(allowed("are Java or listed shared primitives", packages))
                .as(library + " is framework independent");
    }

    /**
     * Pure shared code reaches no file, reflection or machine. {@code StandardCharsets} holds the character set
     * constants and reaches nothing, so that type alone of {@code java.nio} is permitted.
     */
    static ArchRule reachesNoJdkEscape(String library) {
        DescribedPredicate<JavaClass> escapes = DescribedPredicate.describe("escape the program", target -> {
            JavaClass type = target.getBaseComponentType();
            return JavaClass.Predicates.resideInAnyPackage(JDK_ESCAPES).test(type)
                    && !"java.nio.charset.StandardCharsets".equals(type.getName());
        });
        return noClasses()
                .that()
                .resideInAPackage(library + "..")
                .should()
                .dependOnClassesThat(escapes)
                .as(library + " reaches no file, reflection or machine API");
    }

    /**
     * Verification code holds no secret and creates no signature: no private key, key pair, key store or cipher, and no
     * configuration taken from the environment or system properties behind the back of its caller.
     */
    static ArchRule holdsNoSecrets(String library) {
        List<String> secretTypes = List.of(
                "java.security.KeyPair",
                "java.security.KeyPairGenerator",
                "java.security.KeyStore",
                "java.security.spec.PKCS8EncodedKeySpec");
        Map<String, List<String>> forbiddenCalls = Map.of(
                "java.lang.System",
                        List.of(
                                "getenv",
                                "getProperty",
                                "getProperties",
                                "setProperty",
                                "setProperties",
                                "clearProperty"),
                "java.lang.Boolean", List.of("getBoolean"),
                "java.lang.Integer", List.of("getInteger"),
                "java.lang.Long", List.of("getLong"),
                "java.security.Signature", List.of("initSign"),
                "java.security.KeyFactory", List.of("generatePrivate"));
        DescribedPredicate<JavaClass> secrets = anyOf("hold secrets", secretTypes);
        ArchCondition<JavaClass> holdNone = new ArchCondition<>("hold no secret") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                type.getDirectDependenciesFromSelf().stream()
                        .map(dependency -> dependency.getTargetClass().getBaseComponentType())
                        .filter(target -> secrets.test(target)
                                || within(target, "javax.crypto")
                                || target.isAssignableTo("java.security.PrivateKey"))
                        .distinct()
                        .forEach(target -> events.add(SimpleConditionEvent.violated(
                                type, type.getName() + " depends on " + target.getName())));
                Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream())
                        .filter(access -> forbiddenCalls
                                .getOrDefault(access.getTargetOwner().getName(), List.of())
                                .contains(access.getName()))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(type, access.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAPackage(library + "..")
                .should(holdNone)
                .as(library + " holds no secret");
    }

    /**
     * ADR-027: a JDBC service uses no ORM anywhere. An ORM-first service uses it in its persistence adapter and its
     * wiring only, so never in a domain.
     */
    static ArchRule persistenceFollowsTheRegistry(String service, boolean ormFirst) {
        DescribedPredicate<JavaClass> orm = JavaClass.Predicates.resideInAnyPackage(
                "jakarta.persistence..",
                "org.hibernate..",
                "org.springframework.orm..",
                "org.springframework.data.jpa..");
        DescribedPredicate<JavaClass> ormAllowed = JavaClass.Predicates.resideInAnyPackage(
                service + ".dataaccess..",
                service + ".container..",
                service + ".adapter.out.persistence..",
                service + ".config..");
        ArchCondition<JavaClass> followTheRegistry = new ArchCondition<>("use ORM only where the registry allows") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                if (ormFirst && ormAllowed.test(type)) {
                    return;
                }
                type.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> orm.test(dependency.getTargetClass()))
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAPackage(service + "..")
                .should(followTheRegistry)
                .as("persistence of " + service + " follows the registry");
    }

    static ArchRule sharedCodeDependsOnNoService(String shared, List<String> services) {
        return noClasses()
                .that()
                .resideInAPackage(shared + "..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(services.stream().map(s -> s + "..").toArray(String[]::new))
                .as(shared + " depends on no service");
    }

    /** Broker client classes live in the transport module and nowhere else (ADR-028). */
    static ArchRule brokerClientsStayInTransport(String root, String transport) {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .resideOutsideOfPackage(transport + "..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.apache.kafka..", "org.springframework.kafka..")
                .as("broker client classes of " + root + " live only in " + transport);
    }

    /** ADR-029: the authentication libraries are used by the named packages of S02 and by nothing else. */
    static ArchRule authenticationLibrariesStayIn(String root, String... owners) {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .resideOutsideOfPackages(owners)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.security..", "org.bouncycastle..", "com.webauthn4j..")
                .as("authentication libraries of " + root + " are used only by " + String.join(", ", owners));
    }

    /** ADR-029, ADR-030: the JOSE library is used by S02 and the verifier module only. */
    static ArchRule joseLibraryStaysIn(String root, String... owners) {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .resideOutsideOfPackages(owners)
                .should()
                .dependOnClassesThat()
                .resideInAPackage("com.nimbusds..")
                .as("the JOSE library of " + root + " is used only by " + String.join(", ", owners));
    }

    /** ADR-030: money and recovery never depend on the delegated context. */
    static ArchRule takesNoDelegatedContext(String service) {
        return noClasses()
                .that()
                .resideInAPackage(service + "..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("com.ebenyra.infrastructure.delegatedcontext..")
                .as(service + " takes no delegated context");
    }

    /**
     * ADR-030: a handler that is given a context compares its one scope itself, before anything else reads tenant data.
     * The verifier proves who asks; only this comparison proves for which tenant or book.
     */
    static ArchRule contextHandlersCompareTheScope(String root) {
        ArchCondition<JavaMethod> compare = new ArchCondition<>("call requirePlatform, requireTenant or requireBook") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                boolean compares = method.getMethodCallsFromSelf().stream()
                        .anyMatch(call -> call.getTargetOwner()
                                        .getPackageName()
                                        .equals("com.ebenyra.infrastructure.delegatedcontext")
                                && call.getName().matches("require(Platform|Tenant|Book)"));
                if (!compares) {
                    events.add(SimpleConditionEvent.violated(
                            method, method.getFullName() + " takes a context and compares no scope"));
                }
            }
        };
        return methods()
                .that()
                .areDeclaredInClassesThat()
                .resideInAPackage(root + "..")
                .and()
                .areDeclaredInClassesThat()
                .areAnnotatedWith("org.springframework.web.bind.annotation.RestController")
                .and(new DescribedPredicate<JavaMethod>("take a delegated context") {
                    @Override
                    public boolean test(JavaMethod method) {
                        return method.getRawParameterTypes().stream()
                                .anyMatch(type -> type.getName()
                                        .equals("com.ebenyra.infrastructure.delegatedcontext.DelegatedContext"));
                    }
                })
                .should(compare)
                // No owner takes the filter yet; the rule is the gate for the first one.
                .allowEmptyShould(true)
                .as("handlers of " + root + " compare the scope of their context");
    }

    /** A path that is exempt from bearer authentication is declared by the live gateway and by nobody else. */
    static ArchRule selfAuthenticatedPathsAreDeclaredOnlyBy(String root, String... owners) {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .resideOutsideOfPackages(owners)
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("com.ebenyra.infrastructure.platform.SelfAuthenticatedPath")
                .as("only the live gateway of " + root + " exempts a path from bearer authentication");
    }

    /** The edge authentication of people is used by the API gateway and by nobody else (Spec 012, D012-5). */
    static ArchRule edgeAuthenticationIsUsedOnlyBy(String root, String... owners) {
        return noClasses()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .resideOutsideOfPackages(owners)
                .should()
                .dependOnClassesThat()
                .resideInAPackage("com.ebenyra.infrastructure.edgeauthentication..")
                .as("only the API gateway of " + root + " authenticates people at the edge");
    }

    static ArchRule sharedCodeOwnsNoBusinessConcept(String shared) {
        ArchCondition<JavaClass> beTechnical = new ArchCondition<>("not be named after a business concept") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                if (BUSINESS_NAME.matcher(type.getSimpleName()).matches()) {
                    events.add(SimpleConditionEvent.violated(type, type.getName() + " names a business concept"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(shared + "..")
                .should(beTechnical)
                .as(shared + " owns no business concept");
    }

    /** A class with no state and no behaviour exists only to make a package look occupied. */
    static ArchRule noPlaceholderTypes(String root) {
        ArchCondition<JavaClass> haveContent = new ArchCondition<>("declare state or behaviour") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean onlyGeneratedMethods = type.getMethods().stream()
                        .allMatch(method -> type.isRecord()
                                && List.of("equals", "hashCode", "toString").contains(method.getName()));
                boolean empty = type.getFields().isEmpty()
                        && onlyGeneratedMethods
                        && type.getRawInterfaces().isEmpty()
                        && type.getRawSuperclass()
                                .map(parent ->
                                        parent.isEquivalentTo(Object.class) || parent.isEquivalentTo(Record.class))
                                .orElse(true);
                if (empty) {
                    events.add(SimpleConditionEvent.violated(type, type.getName() + " is a placeholder"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .areNotAnnotations()
                // A sealed type is content in itself: it closes the set of its subtypes.
                .and(DescribedPredicate.describe(
                        "are not sealed", (JavaClass type) -> !type.reflect().isSealed()))
                .should(haveContent)
                .as("no type under " + root + " is an empty placeholder");
    }
}
