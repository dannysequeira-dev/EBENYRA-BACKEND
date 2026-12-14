package com.ebenyra.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The rules of ADR-018. Each takes the package it applies to, so that the same rule object runs
 * against production code and against the controlled violations that prove it can fail.
 */
final class ArchitectureRules {

    /** Parts of the JDK through which a decision could reach files, reflection or the machine. */
    private static final String[] JDK_ESCAPES = {
        "java.io..",
        "java.nio..",
        "java.lang.reflect..",
        "java.lang.invoke..",
        "java.lang.foreign..",
        "java.util.prefs.."
    };

    /** Parts of the JDK that are infrastructure. */
    private static final String[] JDK_INFRASTRUCTURE = {"java.sql..", "java.net..", "java.rmi.."};

    /** The technical ports of the shared core. A decision never needs them. */
    private static final List<String> TECHNICAL_PORTS = List.of(
            "com.ebenyra.common.application.ports.UnitOfWork",
            "com.ebenyra.common.application.ports.OutboxWriter",
            "com.ebenyra.common.application.ports.IdempotentCommands",
            "com.ebenyra.common.application.ports.AdmissionGate",
            "com.ebenyra.common.application.ports.AdmissionMode");

    /** What decides whether a command is admitted. The domain never sees any of it. */
    private static final List<String> ADMISSION = List.of(
            "com.ebenyra.common.application.ports.AdmissionGate",
            "com.ebenyra.common.application.ports.AdmissionMode",
            "com.ebenyra.infrastructure.recoveryadmission.FenceLease",
            "com.ebenyra.infrastructure.recoveryadmission.GateView",
            "com.ebenyra.infrastructure.recoveryadmission.LeaseSource",
            "com.ebenyra.common.recoverytrust.ReopeningVerifier",
            "com.ebenyra.infrastructure.recoveryadmission.FenceMonitor",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcAdmissionGate",
            "com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator");

    /** The types through which a class calls another system. */
    private static final List<String> REMOTE_CLIENTS = List.of(
            "org.springframework.web.client.RestClient",
            "org.springframework.web.client.RestTemplate",
            "org.springframework.web.reactive.function.client.WebClient",
            "java.net.http.HttpClient",
            "java.net.Socket");

    /** The shared classes that carry out persistence, publication and transactions. */
    private static final List<String> SHARED_MECHANISMS = List.of(
            "com.ebenyra.infrastructure.outbox.Outbox",
            "com.ebenyra.infrastructure.dataaccess.CommandReceipts",
            "com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork",
            "com.ebenyra.infrastructure.recoveryadmission.FenceMonitor",
            "com.ebenyra.infrastructure.recoveryadmission.HttpFenceLeaseClient",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcAdmissionGate",
            "com.ebenyra.infrastructure.recoveryadmission.JdbcGateView",
            "com.ebenyra.infrastructure.recoveryadmission.FenceCoordinator");

    /** Libraries through which a class queries, transacts or calls a remote system. */
    private static final String[] IO_LIBRARIES = {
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
    private static boolean within(JavaClass type, String root) {
        return type.getPackageName().equals(root) || type.getPackageName().startsWith(root + ".");
    }

    /** The named types and the types nested in them. */
    private static DescribedPredicate<JavaClass> anyOf(String description, List<String> names) {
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

    private static DescribedPredicate<JavaClass> allowed(String description, String... packages) {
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

    /**
     * Routine scheduling is not incident recovery. What runs on a schedule (the use case and the inbound adapter in a
     * {@code schedule} package) may not depend on anything of recovery: the evidence channel to the control plane, the
     * sources that only a recovery run reads, run tickets, reassertion, restore, quarantine, lift, reopening or
     * compensation. It may call the ordinary use case, whose writes the fence and the database admit as for anyone.
     */
    static ArchRule routineSchedulingNeverReachesRecovery(String service) {
        Pattern recovery =
                Pattern.compile(".*(Recovery|Reopen|Lift|Quarantine|Compensat|Reassert|Restore|Ticket|Evidence).*");
        DescribedPredicate<JavaClass> recoveryCode = DescribedPredicate.describe(
                "are code of incident recovery",
                target -> recovery.matcher(target.getBaseComponentType().getSimpleName())
                        .matches());
        return noClasses()
                .that()
                .resideInAnyPackage(service + ".application.schedule..", service + ".adapter.in.schedule..")
                .should()
                .dependOnClassesThat(recoveryCode)
                .allowEmptyShould(true)
                .as("routine scheduling of " + service + " never reaches incident recovery");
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
        DescribedPredicate<JavaClass> theServiceItself = JavaClass.Predicates.resideInAnyPackage(
                service + ".domain..", service + ".application..", service + ".adapter..");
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
        return classes()
                .that()
                .resideInAPackage(service + ".config..")
                .should(onlyWire)
                .allowEmptyShould(true)
                .as("the composition root of " + service + " only wires");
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
                .resideInAPackage(service + ".adapter.out..")
                .and()
                .areTopLevelClasses()
                .should(checkTheTransaction)
                .as("remote adapters of " + service + " refuse to run inside a transaction");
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

    static ArchRule sharedCodeDependsOnNoService(String shared, List<String> services) {
        return noClasses()
                .that()
                .resideInAPackage(shared + "..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(services.stream().map(s -> s + "..").toArray(String[]::new))
                .as(shared + " depends on no service");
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
