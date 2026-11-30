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

    /** Parts of the JDK that are infrastructure. */
    private static final String[] JDK_INFRASTRUCTURE = {"java.sql..", "java.net..", "java.rmi.."};

    /** The technical ports of the shared core. A decision never needs them. */
    private static final List<String> TECHNICAL_PORTS = List.of(
            "com.ebenyra.platform.core.UnitOfWork",
            "com.ebenyra.platform.core.OutboxWriter",
            "com.ebenyra.platform.core.IdempotentCommands");

    /** The shared classes that carry out persistence, publication and transactions. */
    private static final List<String> SHARED_MECHANISMS = List.of(
            "com.ebenyra.platform.Outbox",
            "com.ebenyra.platform.CommandReceipts",
            "com.ebenyra.platform.SpringUnitOfWork");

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
                "are plain Java, shared primitives or the own domain",
                "com.ebenyra.money..",
                "com.ebenyra.platform.core..",
                service + ".domain..");
        DescribedPredicate<JavaClass> forbidden = JavaClass.Predicates.resideInAnyPackage(
                        "java.io..", "java.nio..", "java.lang.reflect..")
                .or(anyOf("are technical ports", TECHNICAL_PORTS));
        return classes()
                .that()
                .resideInAPackage(service + ".domain..")
                .should()
                .onlyDependOnClassesThat(DescribedPredicate.describe(
                        shared.getDescription(),
                        (JavaClass target) -> shared.test(target) && !forbidden.test(target.getBaseComponentType())))
                .as("the domain of " + service + " depends on no outer layer or framework");
    }

    /** Application: no adapter and no framework. A logging facade is allowed. */
    static ArchRule applicationDependsOnNoAdapterOrFramework(String service) {
        return classes()
                .that()
                .resideInAPackage(service + ".application..")
                .should()
                .onlyDependOnClassesThat(allowed(
                        "are Java (not SQL or networking), shared primitives, logging, domain or application",
                        "com.ebenyra.money..",
                        "com.ebenyra.platform.core..",
                        "org.slf4j..",
                        service + ".domain..",
                        service + ".application.."))
                .as("the application layer of " + service + " depends on no concrete adapter or framework");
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
                        .anyMatch(port -> port.getPackageName().startsWith(service + ".application.port")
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
                        .filter(type -> type.getPackageName().startsWith(service + ".adapter.out"))
                        .filter(type ->
                                !type.isInterface() && !type.getModifiers().contains(JavaModifier.ABSTRACT))
                        .anyMatch(type -> implementsByName(type, port));
                if (!implemented) {
                    events.add(SimpleConditionEvent.violated(
                            port, port.getName() + " has no implementation in an outbound adapter"));
                }
                scope.stream()
                        .filter(type -> type.getPackageName().startsWith(service + ".config"))
                        .filter(type -> implementsByName(type, port))
                        .forEach(type -> events.add(SimpleConditionEvent.violated(
                                type, type.getName() + " implements a port in the composition root")));
                boolean used = port.getDirectDependenciesToSelf().stream()
                        .map(dependency -> dependency.getOriginClass().getPackageName())
                        .anyMatch(origin -> origin.startsWith(service + ".application")
                                && !origin.startsWith(service + ".application.port"));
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
        ArchCondition<JavaClass> onlyWire = new ArchCondition<>("only wire") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                Stream.concat(type.getMethodCallsFromSelf().stream(), type.getMethodReferencesFromSelf().stream())
                        .filter(access -> working.or(network).test(access.getTargetOwner()))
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
