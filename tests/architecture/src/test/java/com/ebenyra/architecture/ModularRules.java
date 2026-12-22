package com.ebenyra.architecture;

import static com.ebenyra.architecture.ArchitectureRules.within;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The package rules of a modular Rich service (ADR-026), below its root package. Each takes the root, so that the same
 * rule object runs against production code and against the controlled violations. A rule over an optional adapter module
 * may select nothing only when the service has no such module; every other rule must select something.
 */
final class ModularRules {

    private static final String APPLICATION_ANNOTATION = "org.springframework.boot.autoconfigure.SpringBootApplication";

    private static final String TRUST = "com.ebenyra.common.recoverytrust";

    private ModularRules() {}

    /**
     * Every rule of one service.
     *
     * @param kinds the module kinds that the registry gives the service
     * @param transactions whether this is Transactions, which alone verifies recovery statements in its use cases and
     *     has backlog gauges in its inbound module (spec 008, E1 and E2)
     * @param scope the classes in which implementations and users of ports are looked for
     */
    static List<ArchRule> all(String root, Set<String> kinds, boolean transactions, JavaClasses scope) {
        boolean application = kinds.contains("application");
        boolean dataaccess = kinds.contains("dataaccess");
        boolean messaging = kinds.contains("messaging");
        boolean remote = kinds.contains("integration") || messaging;
        boolean outbound = dataaccess || remote;
        return List.of(
                coreIsPure(root),
                domainServiceIsPure(root, transactions),
                domainServiceHoldsNoStoredDocuments(root),
                policiesKnowOnlyThePrimitives(root),
                admissionIsNotDecidedInTheDomain(root, transactions),
                ArchitectureRules.holdsNoSecrets(root + ".domain"),
                adapterSlicesAreIndependent(root, application || outbound),
                messagingHasNoRemoteClient(root, messaging),
                applicationUsesOnlyInputPortsAndDtos(root, application),
                applicationContractsHideTheCore(root),
                outboundAdaptersAreIndependent(root, outbound),
                outboundAdaptersSeeOnlyContracts(root, outbound),
                dataaccessHasNoWeb(root, dataaccess),
                persistedEntitiesNeverSeeTheCore(root, dataaccess),
                portsAreOnlyInterfaces(root),
                inputServicePortsExposeNoEntity(root),
                adaptersBeyondDataaccessUseNoDatabase(root, remote),
                inputServicePortsHaveASeparateImpl(root, scope),
                adaptersImplementPorts(root, outbound),
                outputPortsAreImplementedAndUsed(root, scope, outbound),
                containerOnlyWires(root),
                onlyTheContainerStartsTheApplication(root),
                ArchitectureRules.theEntryPointOnlyStarts(root + ".container"),
                classesSitInSemanticPackages(root),
                applicationMetricsHoldOnlyBacklogGauges(root, transactions),
                remoteClientsRefuseOpenTransactions(root, remote),
                ArchitectureRules.packagesAreFreeOfCycles(root));
    }

    private static DescribedPredicate<JavaClass> plainJavaAnd(String description, String... packages) {
        DescribedPredicate<JavaClass> listed = ArchitectureRules.allowed(description, packages);
        DescribedPredicate<JavaClass> escapes = JavaClass.Predicates.resideInAnyPackage(ArchitectureRules.JDK_ESCAPES);
        return DescribedPredicate.describe(
                description, (JavaClass target) -> listed.test(target) && !escapes.test(target.getBaseComponentType()));
    }

    /** Decisions use plain Java, the shared domain primitives and themselves: so no technical port either. */
    static ArchRule coreIsPure(String root) {
        return classes()
                .that()
                .resideInAPackage(root + ".domain.core..")
                .should()
                .onlyDependOnClassesThat(plainJavaAnd(
                        "are plain Java, shared domain primitives or the core",
                        "com.ebenyra.common.domain..",
                        root + ".domain.core.."))
                .as("the core of " + root + " is pure");
    }

    /**
     * Use cases add the application contracts and a logging facade, and no framework, driver or protocol: no Spring at
     * all, stereotypes included (spec 008, D008-7).
     */
    static ArchRule domainServiceIsPure(String root, boolean trust) {
        List<String> packages = new ArrayList<>(List.of(
                "com.ebenyra.common.domain..",
                "com.ebenyra.common.application..",
                "org.slf4j..",
                root + ".domain.core..",
                root + ".domain.service.."));
        if (trust) {
            packages.add(TRUST + "..");
        }
        return classes()
                .that()
                .resideInAPackage(root + ".domain.service..")
                .should()
                .onlyDependOnClassesThat(plainJavaAnd(
                        "are plain Java, shared contracts, logging or the own domain", packages.toArray(String[]::new)))
                .as("the domain service of " + root + " uses no framework, driver or protocol");
    }

    /**
     * A stored command document (the receipt of an idempotent command) belongs to data access, which owns the table it
     * is kept in. A use case reaches idempotency through its own ports, never through the shared
     * {@code IdempotentCommands}.
     */
    static ArchRule domainServiceHoldsNoStoredDocuments(String root) {
        return noClasses()
                .that()
                .resideInAPackage(root + ".domain.service..")
                .should()
                .dependOnClassesThat(ArchitectureRules.anyOf(
                        "store command documents", List.of("com.ebenyra.common.application.ports.IdempotentCommands")))
                .as("the domain service of " + root + " stores no command document (that is data access)");
    }

    /**
     * The permission names are shared by inbound code and use cases, so they know only plain Java and the shared domain
     * primitives: no port, use case, mapper, DTO or core type, and no other service package.
     */
    static ArchRule policiesKnowOnlyThePrimitives(String root) {
        return classes()
                .that()
                .resideInAPackage(root + ".domain.service.policies..")
                .should()
                .onlyDependOnClassesThat(plainJavaAnd(
                        "are plain Java or shared domain primitives",
                        "com.ebenyra.common.domain..",
                        root + ".domain.service.policies.."))
                .as("the permission names of " + root + " depend only on plain Java and common-domain");
    }

    /**
     * Admission and the fence are decided nowhere in the core. Use cases state the admission mode of a command through
     * the application contracts (plan 008), and Transactions verifies lift and reopening statements (spec 008, E1); no
     * other admission or fence type is visible to them.
     */
    static ArchRule admissionIsNotDecidedInTheDomain(String root, boolean trust) {
        List<String> permitted = new ArrayList<>(List.of(
                "com.ebenyra.common.application.ports.AdmissionGate",
                "com.ebenyra.common.application.ports.AdmissionMode",
                // What admitted work receives, for use cases that compare their authorization with it (never the core).
                "com.ebenyra.common.application.ports.AdmittedContext"));
        if (trust) {
            permitted.add(TRUST + ".ReopeningVerifier");
            permitted.add(TRUST + ".LiftVerifier");
        }
        DescribedPredicate<JavaClass> anyAdmission =
                ArchitectureRules.anyOf("take part in admission", ArchitectureRules.ADMISSION);
        DescribedPredicate<JavaClass> beyondContracts = ArchitectureRules.anyOf(
                "take part in admission",
                ArchitectureRules.ADMISSION.stream()
                        .filter(name -> !permitted.contains(name))
                        .toList());
        ArchCondition<JavaClass> notDecide = new ArchCondition<>("not decide admission") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                DescribedPredicate<JavaClass> forbidden =
                        within(type, root + ".domain.core") ? anyAdmission : beyondContracts;
                type.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> forbidden.test(dependency.getTargetClass()))
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + ".domain..")
                .should(notDecide)
                .as("the domain of " + root + " does not decide admission");
    }

    /** Inbound code sees input ports, DTOs and the permission names, and neither queries, transacts, publishes nor calls out. */
    static ArchRule applicationUsesOnlyInputPortsAndDtos(String root, boolean present) {
        DescribedPredicate<JavaClass> working = JavaClass.Predicates.resideInAnyPackage(ArchitectureRules.IO_LIBRARIES)
                .or(ArchitectureRules.anyOf("are remote clients", ArchitectureRules.REMOTE_CLIENTS))
                .or(ArchitectureRules.anyOf("are technical ports", ArchitectureRules.TECHNICAL_PORTS))
                .or(ArchitectureRules.anyOf("are shared mechanisms", ArchitectureRules.SHARED_MECHANISMS));
        DescribedPredicate<JavaClass> forbidden =
                DescribedPredicate.describe("are past the input ports and DTOs", target -> {
                    JavaClass type = target.getBaseComponentType();
                    boolean pastThePorts = within(type, root)
                            && !within(type, root + ".domain.service.ports.input")
                            && !within(type, root + ".domain.service.dto")
                            && !within(type, root + ".domain.service.policies")
                            && !within(type, root + ".application");
                    return pastThePorts || working.test(type);
                });
        return noClasses()
                .that()
                .resideInAPackage(root + ".application..")
                .should()
                .dependOnClassesThat(forbidden)
                .allowEmptyShould(!present)
                .as("the inbound application of " + root + " uses only input ports and DTOs");
    }

    /**
     * What a caller of the application is given states its own types: no DTO, input port or permission name of the
     * domain service depends on the core, so an aggregate, a value or an enum of the core never crosses the boundary.
     * Use cases map between the two. The shared domain primitives (money, scope, errors) are not the core of a service.
     */
    static ArchRule applicationContractsHideTheCore(String root) {
        return noClasses()
                .that()
                .resideInAnyPackage(
                        root + ".domain.service.dto..",
                        root + ".domain.service.ports.input..",
                        root + ".domain.service.policies..",
                        root + ".application..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + ".domain.core..")
                .as("the DTOs, input ports and permission names of " + root + " do not depend on its core");
    }

    private static final List<String> OUTBOUND = List.of("dataaccess", "integration", "messaging");

    private static String[] outboundPackages(String root) {
        return OUTBOUND.stream().map(kind -> root + "." + kind + "..").toArray(String[]::new);
    }

    static ArchRule outboundAdaptersAreIndependent(String root, boolean present) {
        ArchCondition<JavaClass> standAlone = new ArchCondition<>("not depend on another adapter") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                List<String> others = Stream.concat(Stream.of("application", "container"), OUTBOUND.stream())
                        .map(kind -> root + "." + kind)
                        .filter(other -> !within(type, other))
                        .toList();
                type.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> others.stream()
                                .anyMatch(other ->
                                        within(dependency.getTargetClass().getBaseComponentType(), other)))
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(outboundPackages(root))
                .should(standAlone)
                .allowEmptyShould(!present)
                .as("outbound adapters of " + root + " depend on no other adapter, application or container");
    }

    /**
     * The standard's matrix: of the domain service an adapter sees its ports and DTOs, never an implementation. Only
     * what drives the application, a message listener or an outbox relay, sees an input port.
     */
    static ArchRule outboundAdaptersSeeOnlyContracts(String root, boolean present) {
        ArchCondition<JavaClass> seeContracts = new ArchCondition<>("see only the contracts that are theirs") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean drives = drivesTheApplication(root).test(type);
                type.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> {
                            JavaClass target = dependency.getTargetClass().getBaseComponentType();
                            if (!within(target, root + ".domain.service")) {
                                return false;
                            }
                            if (within(target, root + ".domain.service.ports.input")) {
                                return !drives;
                            }
                            return !within(target, root + ".domain.service.ports")
                                    && !within(target, root + ".domain.service.dto");
                        })
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(outboundPackages(root))
                .should(seeContracts)
                .allowEmptyShould(!present)
                .as("outbound adapters of " + root + " see only ports and DTOs of the domain service");
    }

    private static DescribedPredicate<JavaClass> drivesTheApplication(String root) {
        return JavaClass.Predicates.resideInAnyPackage(
                root + ".messaging.listeners..", root + ".messaging.outbox.relay..");
    }

    /** Only data access stores. An integration or messaging adapter has no database of its own to talk to. */
    static ArchRule adaptersBeyondDataaccessUseNoDatabase(String root, boolean present) {
        return noClasses()
                .that()
                .resideInAnyPackage(root + ".integration..", root + ".messaging..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "java.sql..",
                        "javax.sql..",
                        "org.springframework.jdbc..",
                        "jakarta.persistence..",
                        "org.hibernate..",
                        "org.flywaydb..",
                        "org.postgresql..")
                .allowEmptyShould(!present)
                .as("the integration and messaging of " + root + " use no database");
    }

    /** A caller of an input port speaks DTOs and values: an aggregate stays behind the port. */
    static ArchRule inputServicePortsExposeNoEntity(String root) {
        ArchCondition<JavaClass> exposeNoEntity = new ArchCondition<>("have no core entity in a method signature") {
            @Override
            public void check(JavaClass port, ConditionEvents events) {
                port.getAllMethods().stream()
                        .filter(method -> within(method.getOwner(), root))
                        .forEach(method -> {
                            Stream<JavaType> signature = Stream.concat(
                                    Stream.of(method.getReturnType()), method.getParameterTypes().stream());
                            signature
                                    .flatMap(type -> type.getAllInvolvedRawTypes().stream())
                                    .map(JavaClass::getBaseComponentType)
                                    .filter(type -> within(type, root + ".domain.core.entities"))
                                    .distinct()
                                    .forEach(type -> events.add(SimpleConditionEvent.violated(
                                            port, method.getFullName() + " exposes " + type.getName())));
                        });
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + ".domain.service.ports.input.service..")
                .should(exposeNoEntity)
                .as("input service ports of " + root + " expose no core entity");
    }

    static ArchRule dataaccessHasNoWeb(String root, boolean present) {
        return noClasses()
                .that()
                .resideInAPackage(root + ".dataaccess..")
                .should()
                .dependOnClassesThat(JavaClass.Predicates.resideInAnyPackage(
                                "org.springframework.web..",
                                "org.springframework.http..",
                                "jakarta.servlet..",
                                "java.net.http..",
                                // HTTP errors, security and transport of the services.
                                "com.ebenyra.infrastructure.platform..")
                        .or(ArchitectureRules.anyOf("are remote clients", ArchitectureRules.REMOTE_CLIENTS)))
                .allowEmptyShould(!present)
                .as("the data access of " + root + " has no web or HTTP client API");
    }

    /** A persisted representation is its own type, mapped to the domain and never holding it. */
    static ArchRule persistedEntitiesNeverSeeTheCore(String root, boolean present) {
        return noClasses()
                .that()
                .resideInAPackage(root + ".dataaccess..entities..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + ".domain.core..")
                .allowEmptyShould(!present)
                .as("persisted entities of " + root + " never depend on the core");
    }

    static ArchRule portsAreOnlyInterfaces(String root) {
        return classes()
                .that()
                .resideInAPackage(root + ".domain.service.ports..")
                .and()
                .areTopLevelClasses()
                .should()
                .beInterfaces()
                .as("ports of " + root + " are interfaces");
    }

    private static boolean concreteImplementationOf(JavaClass type, JavaClass port) {
        return !type.isInterface()
                && !type.getModifiers().contains(JavaModifier.ABSTRACT)
                && type.getAllRawInterfaces().stream()
                        .anyMatch(candidate -> candidate.getName().equals(port.getName()));
    }

    private static void refuseContainerImplementations(
            String root, JavaClasses scope, JavaClass port, ConditionEvents events) {
        scope.stream()
                .filter(type -> within(type, root + ".container"))
                .filter(type -> concreteImplementationOf(type, port))
                .forEach(type -> events.add(SimpleConditionEvent.violated(
                        type, type.getName() + " implements a port in the composition root")));
    }

    static ArchRule inputServicePortsHaveASeparateImpl(String root, JavaClasses scope) {
        ArchCondition<JavaClass> haveAnImpl = new ArchCondition<>("have a separate Impl in the domain service") {
            @Override
            public void check(JavaClass port, ConditionEvents events) {
                boolean implemented = scope.stream()
                        .filter(type -> within(type, root + ".domain.service"))
                        .filter(type -> !within(type, root + ".domain.service.ports"))
                        .filter(type -> type.getSimpleName().endsWith("Impl"))
                        .anyMatch(type -> concreteImplementationOf(type, port));
                if (!implemented) {
                    events.add(SimpleConditionEvent.violated(
                            port, port.getName() + " has no separate Impl in the domain service"));
                }
                refuseContainerImplementations(root, scope, port, events);
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + ".domain.service.ports.input.service..")
                .and()
                .areInterfaces()
                .and()
                .areTopLevelClasses()
                .should(haveAnImpl)
                .as("every input service port of " + root + " has a separate implementation");
    }

    /**
     * An adapter implements an output or data access port. A message listener and an outbox relay drive the application
     * instead, so they call an input port. Rows, SQL details, mappers and message types are not adapters.
     */
    static ArchRule adaptersImplementPorts(String root, boolean present) {
        String ports = root + ".domain.service.ports";
        ArchCondition<JavaClass> beAnAdapter = new ArchCondition<>("implement a port, or drive an input port") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean drives = drivesTheApplication(root).test(type);
                if (drives) {
                    boolean calls = type.getDirectDependenciesFromSelf().stream()
                            .anyMatch(dependency -> within(dependency.getTargetClass(), ports + ".input"));
                    if (!calls) {
                        events.add(SimpleConditionEvent.violated(type, type.getName() + " calls no input port"));
                    }
                    return;
                }
                boolean implementsPort = type.getAllRawInterfaces().stream()
                        .anyMatch(port -> within(port, ports + ".output")
                                || within(port, ports + ".dataaccess")
                                || ArchitectureRules.TECHNICAL_PORTS.contains(port.getName()));
                if (!implementsPort) {
                    events.add(SimpleConditionEvent.violated(type, type.getName() + " implements no port"));
                }
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(outboundPackages(root))
                .and()
                .resideOutsideOfPackages(
                        root + "..entities..", root + "..repositories..", root + "..mappers..", root + "..messages..")
                .and()
                .areTopLevelClasses()
                .and()
                .areNotInterfaces()
                .and()
                .areNotEnums()
                .and()
                .areNotAssignableTo(Throwable.class)
                .should(beAnAdapter)
                .allowEmptyShould(!present)
                .as("adapters of " + root + " implement declared ports");
    }

    static ArchRule outputPortsAreImplementedAndUsed(String root, JavaClasses scope, boolean present) {
        ArchCondition<JavaClass> beRealBoundaries = new ArchCondition<>("be implemented and used") {
            @Override
            public void check(JavaClass port, ConditionEvents events) {
                boolean implemented = scope.stream()
                        .filter(type -> OUTBOUND.stream().anyMatch(kind -> within(type, root + "." + kind)))
                        .anyMatch(type -> concreteImplementationOf(type, port));
                if (!implemented) {
                    events.add(SimpleConditionEvent.violated(
                            port, port.getName() + " has no implementation in an outbound adapter"));
                }
                refuseContainerImplementations(root, scope, port, events);
                boolean used = port.getDirectDependenciesToSelf().stream()
                        .map(dependency -> dependency.getOriginClass())
                        .anyMatch(origin -> within(origin, root + ".domain.service")
                                && !within(origin, root + ".domain.service.ports"));
                if (!used) {
                    events.add(SimpleConditionEvent.violated(port, port.getName() + " is used by no use case"));
                }
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(
                        root + ".domain.service.ports.output..", root + ".domain.service.ports.dataaccess..")
                .and()
                .areInterfaces()
                .and()
                .areTopLevelClasses()
                .and(DescribedPredicate.describe(
                        "are not sealed result types",
                        (JavaClass type) -> !type.reflect().isSealed()))
                .should(beRealBoundaries)
                .allowEmptyShould(!present)
                .as("every output port of " + root + " is implemented by an adapter and used");
    }

    static ArchRule containerOnlyWires(String root) {
        return ArchitectureRules.onlyWires(
                        root + ".container..",
                        root + ".domain..",
                        root + ".application..",
                        root + ".dataaccess..",
                        root + ".messaging..",
                        root + ".integration..")
                .as("the container of " + root + " only wires");
    }

    static ArchRule onlyTheContainerStartsTheApplication(String root) {
        return classes()
                .that()
                .resideInAPackage(root + "..")
                .and()
                .areAnnotatedWith(APPLICATION_ANNOTATION)
                .should()
                .resideInAPackage(root + ".container")
                .as("only the container of " + root + " is a Spring Boot application");
    }

    /**
     * The packages that the standard names, and no others: each is matched exactly, so that a package below one of them
     * is no semantic package. Entries ending in {@code ..} do not exist. The classes of a module sit directly in one of
     * these. An aggregate of data access has the four below its own name.
     */
    static List<String> semanticPackages(String root) {
        List<String> packages = new ArrayList<>();
        Stream.of("entities", "valueobjects", "events", "exceptions", "services", "policies")
                .forEach(name -> packages.add(root + ".domain.core." + name));
        Stream.of(
                        "ports.input.service",
                        "ports.input.message",
                        "ports.output",
                        "ports.output.message",
                        "ports.dataaccess",
                        "dto.command",
                        "dto.query",
                        "dto.response",
                        "dto.message",
                        "services",
                        "handlers.command",
                        "handlers.query",
                        "handlers.message",
                        "mappers",
                        "saga",
                        "outbox",
                        // Permission names, which inbound code and use cases share (the standard's policies).
                        "policies")
                .forEach(name -> packages.add(root + ".domain.service." + name));
        Stream.of("rest.controllers", "websocket", "scheduling", "exceptions.handlers")
                .forEach(name -> packages.add(root + ".application." + name));
        // Spec 008, E2: the one metrics package of the inbound module, with the one class that
        // applicationMetricsHoldOnlyBacklogGauges names.
        packages.add(root + ".application.metrics");
        Stream.of("entities", "repositories", "mappers", "adapters")
                .forEach(name -> packages.add(root + ".dataaccess.*." + name));
        packages.add(root + ".dataaccess.outbox");
        packages.add(root + ".dataaccess.inbox");
        // By responsibility, as the standard says: remote clients, crypto, clocks and metrics, and the guard that
        // stands in for
        // the protection services until they exist.
        Stream.of("http", "grpc", "crypto", "clocks", "metrics", "guard")
                .forEach(name -> packages.add(root + ".integration." + name));
        Stream.of("listeners", "publishers", "mappers", "messages.inbound", "messages.outbound", "outbox.relay")
                .forEach(name -> packages.add(root + ".messaging." + name));
        packages.add(root + ".container.configuration");
        return packages;
    }

    static ArchRule classesSitInSemanticPackages(String root) {
        List<String> packages = semanticPackages(root);
        DescribedPredicate<JavaClass> placed = JavaClass.Predicates.resideInAnyPackage(packages.toArray(String[]::new));
        ArchCondition<JavaClass> sitSomewhereNamed = new ArchCondition<>("sit in a semantic package") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                boolean entryPoint = type.getPackageName().equals(root + ".container")
                        && type.isAnnotatedWith(APPLICATION_ANNOTATION);
                if (!entryPoint && !placed.test(type)) {
                    events.add(SimpleConditionEvent.violated(
                            type, type.getName() + " is in no semantic package of its module"));
                }
                // The standard names the outbox and the inbox of data access and nothing below them: they are no
                // aggregate, so the aggregate packages (entities, repositories, mappers, adapters) are not theirs.
                for (String flat : List.of(root + ".dataaccess.outbox", root + ".dataaccess.inbox")) {
                    if (within(type, flat) && !type.getPackageName().equals(flat)) {
                        events.add(SimpleConditionEvent.violated(
                                type, type.getName() + " is below " + flat + ", which has no sub-packages"));
                    }
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + "..")
                .should(sitSomewhereNamed)
                .as("every class of " + root + " sits in a semantic package");
    }

    /** Spec 008, E2: only Transactions has {@code application.metrics}, and it holds only {@code BacklogGauges}. */
    static ArchRule applicationMetricsHoldOnlyBacklogGauges(String root, boolean transactions) {
        ArchCondition<JavaClass> beTheBacklogGauges = new ArchCondition<>("not add to application.metrics") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                String name = type.getName()
                        .substring(type.getName().lastIndexOf('.') + 1)
                        .split("\\$", 2)[0];
                if (within(type, root + ".application.metrics") && !(transactions && "BacklogGauges".equals(name))) {
                    events.add(SimpleConditionEvent.violated(
                            type, type.getName() + " is not the one class application.metrics may hold"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(root + "..")
                .should(beTheBacklogGauges)
                .as("application.metrics of " + root + " holds only BacklogGauges");
    }

    /** Messaging publishes through a broker; calling another system is the work of an integration adapter. */
    static ArchRule messagingHasNoRemoteClient(String root, boolean present) {
        return noClasses()
                .that()
                .resideInAPackage(root + ".messaging..")
                .should()
                .dependOnClassesThat(JavaClass.Predicates.resideInAnyPackage(
                                "java.net.http..",
                                "org.springframework.web.client..",
                                "org.springframework.web.reactive.function.client..")
                        .or(ArchitectureRules.anyOf("are remote clients", ArchitectureRules.REMOTE_CLIENTS)))
                .allowEmptyShould(!present)
                .as("the messaging of " + root + " has no remote client");
    }

    /**
     * The slice independence that the legacy layout has between adapter kinds. Each package below the application,
     * integration and messaging modules is a slice, and in data access the outbox and the inbox stand apart from each
     * other and from the aggregates. In messaging, the listeners, publishers and outbox share the message types and
     * their mappers, which depend on no slice.
     */
    static ArchRule adapterSlicesAreIndependent(String root, boolean present) {
        ArchCondition<JavaClass> standAlone = new ArchCondition<>("not depend on another slice of its module") {
            @Override
            public void check(JavaClass type, ConditionEvents events) {
                String from = slice(root, type);
                if (from == null) {
                    return;
                }
                type.getDirectDependenciesFromSelf().stream()
                        .filter(dependency -> {
                            String to = slice(root, dependency.getTargetClass().getBaseComponentType());
                            return to != null && !maySee(from, to);
                        })
                        .forEach(dependency ->
                                events.add(SimpleConditionEvent.violated(type, dependency.getDescription())));
            }
        };
        return classes()
                .that()
                .resideInAnyPackage(
                        root + ".application..", root + ".dataaccess..", root + ".integration..", root + ".messaging..")
                .should(standAlone)
                .allowEmptyShould(!present)
                .as("adapter slices of " + root + " do not depend on each other");
    }

    /** {@code module.slice}, or null for a class that is in no adapter module. */
    private static String slice(String root, JavaClass type) {
        for (String module : List.of("application", "dataaccess", "integration", "messaging")) {
            String base = root + "." + module;
            if (within(type, base)) {
                String below = type.getPackageName().length() > base.length()
                        ? type.getPackageName().substring(base.length() + 1).split("\\.", 2)[0]
                        : "";
                boolean aggregate = "dataaccess".equals(module) && !"outbox".equals(below) && !"inbox".equals(below);
                return module + "." + (aggregate ? "aggregates" : below);
            }
        }
        return null;
    }

    private static boolean maySee(String from, String to) {
        // Dependencies between modules are judged by the other rules.
        if (from.equals(to) || !from.split("\\.", 2)[0].equals(to.split("\\.", 2)[0])) {
            return true;
        }
        if ("messaging.mappers".equals(from)) {
            return "messaging.messages".equals(to);
        }
        return !"messaging.messages".equals(from)
                && ("messaging.messages".equals(to) || "messaging.mappers".equals(to));
    }

    static ArchRule remoteClientsRefuseOpenTransactions(String root, boolean present) {
        return ArchitectureRules.refusesOpenTransactions(root + ".integration..", root + ".messaging..")
                .allowEmptyShould(!present)
                .as("remote clients of " + root + " refuse to run inside a transaction");
    }
}
