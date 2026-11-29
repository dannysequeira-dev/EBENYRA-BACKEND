package com.ebenyra.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The rules of ADR-018. Each takes the package it applies to, so that the same rule object runs
 * against production code and against the controlled violations that prove it can fail.
 */
final class ArchitectureRules {

    /** Parts of the JDK that are infrastructure. */
    private static final String[] JDK_INFRASTRUCTURE = {"java.sql..", "java.net..", "java.rmi.."};

    /** Vocabulary of business domains. Shared code may not declare a type that carries it. */
    private static final Pattern BUSINESS_NAME =
            Pattern.compile(".*(Wallet|Ledger|Journal|Hold|Reservation|Payment|Payout|Wager|Ticket|Settlement|Deposit"
                    + "|Withdraw|Freeze|Reconcil|Saga|Money(Operation|Intent)).*");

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

    /** Domain: no application, adapter, framework, persistence, messaging, serialization or HTTP. */
    static ArchRule domainIsPure(String service) {
        return classes()
                .that()
                .resideInAPackage(service + ".domain..")
                .should()
                .onlyDependOnClassesThat(allowed(
                        "are Java (not SQL or networking), shared primitives or the own domain",
                        "com.ebenyra.money..",
                        "com.ebenyra.platform.core..",
                        service + ".domain.."))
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
                        service + ".adapter.out..",
                        service + ".application.port..",
                        "java.sql..",
                        "javax.sql..",
                        "org.springframework.jdbc..",
                        "org.springframework.transaction..",
                        "org.springframework.dao..",
                        "org.springframework.web.client..")
                .or(DescribedPredicate.describe(
                        "are technical ports of the shared core",
                        target -> List.of(
                                        "com.ebenyra.platform.core.UnitOfWork",
                                        "com.ebenyra.platform.core.OutboxWriter",
                                        "com.ebenyra.platform.core.IdempotentCommands")
                                .contains(target.getName())));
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
                                || port.getPackageName().equals("com.ebenyra.platform.core"));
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
                .arePublic()
                .and()
                .areNotInterfaces()
                .and()
                .areNotEnums()
                .and()
                .areNotRecords()
                .should(implementAPort)
                .as("outbound adapters of " + service + " implement declared ports");
    }

    /** A port that nothing implements is a layer that exists only on paper. */
    static ArchRule declaredPortsAreImplemented(String service, JavaClasses scope) {
        ArchCondition<JavaClass> beImplemented = new ArchCondition<>("be implemented outside the core") {
            @Override
            public void check(JavaClass port, ConditionEvents events) {
                boolean implemented = scope.stream()
                        .filter(type -> type.getPackageName().startsWith(service + ".adapter")
                                || type.getPackageName().startsWith(service + ".config"))
                        .anyMatch(type -> type.getAllRawInterfaces().contains(port));
                if (!implemented) {
                    events.add(SimpleConditionEvent.violated(port, port.getName() + " has no implementation"));
                }
            }
        };
        return classes()
                .that()
                .resideInAPackage(service + ".application.port..")
                .and()
                .areInterfaces()
                .and(DescribedPredicate.describe(
                        "are not sealed result types",
                        (JavaClass type) -> !type.reflect().isSealed()))
                .should(beImplemented)
                .as("every port of " + service + " is implemented by an adapter or the composition root");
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
                        service + ".adapter.in..",
                        service + ".adapter.out..",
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
                boolean empty = type.getFields().isEmpty()
                        && type.getMethods().isEmpty()
                        && type.getRawInterfaces().isEmpty()
                        && type.getRawSuperclass()
                                .map(parent -> parent.isEquivalentTo(Object.class))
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
