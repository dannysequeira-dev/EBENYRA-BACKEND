package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** The mandatory gate over the compiled production classes of every module. */
class ProductionArchitectureTest {

    private enum Profile {
        RICH_DDD,
        MODERATE_DDD
    }

    /** Every deployable service and its ADR-018 profile. A new service must be added here. */
    private static final Map<String, Profile> SERVICES = Map.of(
            "com.ebenyra.wallet", Profile.RICH_DDD,
            "com.ebenyra.ledger", Profile.RICH_DDD,
            "com.ebenyra.transactions", Profile.RICH_DDD,
            "com.ebenyra.reconciliation", Profile.MODERATE_DDD);

    /**
     * Temporary: services that predate ADR-018 and have not been refactored yet. Layer rules do not
     * run on them. Every other rule does. This set only shrinks, and it is deleted when empty; no
     * new service may be added to it.
     */
    private static final Set<String> PENDING_REFACTOR =
            Set.of("com.ebenyra.ledger", "com.ebenyra.transactions", "com.ebenyra.reconciliation");

    private static final List<String> SHARED = List.of("com.ebenyra.money", "com.ebenyra.platform");

    private static final Path REPOSITORY = Path.of("..", "..");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ebenyra");

    private static List<String> services() {
        return SERVICES.keySet().stream().sorted().toList();
    }

    private static DynamicTest test(ArchRule rule) {
        return DynamicTest.dynamicTest(rule.getDescription(), () -> rule.check(PRODUCTION));
    }

    /** Guards against a gate that passes because it looked at nothing. */
    @Test
    void theGateInspectsEveryProductionService() {
        for (String service : services()) {
            assertThat(PRODUCTION.stream().filter(type -> type.getPackageName().startsWith(service)))
                    .as("compiled classes of %s", service)
                    .isNotEmpty();
        }
        List<String> applications = PRODUCTION.stream()
                .filter(type -> type.isAnnotatedWith("org.springframework.boot.autoconfigure.SpringBootApplication"))
                .map(JavaClass::getPackageName)
                .sorted()
                .toList();
        assertThat(applications).containsExactlyElementsOf(services());
        assertThat(SourceTree.servicesWithCode(REPOSITORY))
                .as("every service directory with code is registered with a profile")
                .containsExactlyElementsOf(services().stream()
                        .map(service -> service.substring(service.lastIndexOf('.') + 1))
                        .toList());
        assertThat(PRODUCTION.stream().map(JavaClass::getSimpleName)).doesNotContain("ProductionArchitectureTest");
    }

    @TestFactory
    Stream<DynamicTest> structuralRulesHoldEverywhere() {
        Stream<ArchRule> global = Stream.of(
                ArchitectureRules.packagesAreFreeOfCycles("com.ebenyra"),
                ArchitectureRules.noPlaceholderTypes("com.ebenyra"),
                ArchitectureRules.isFrameworkFree("com.ebenyra.money"),
                // The part of the shared code that domain and application layers may use.
                ArchitectureRules.isFrameworkFree("com.ebenyra.platform.core", "com.ebenyra.money.."));
        Stream<ArchRule> shared = SHARED.stream()
                .flatMap(library -> Stream.of(
                        ArchitectureRules.sharedCodeDependsOnNoService(library, services()),
                        ArchitectureRules.sharedCodeOwnsNoBusinessConcept(library)));
        Stream<ArchRule> isolation =
                services().stream().map(service -> ArchitectureRules.servicesDoNotImportEachOther(service, services()));
        return Stream.of(global, shared, isolation).flatMap(rules -> rules).map(ProductionArchitectureTest::test);
    }

    @TestFactory
    Stream<DynamicTest> layerRulesHoldForEveryRefactoredService() {
        Stream<DynamicTest> layered = services().stream()
                .filter(service -> !PENDING_REFACTOR.contains(service))
                .flatMap(service -> Stream.of(
                                ArchitectureRules.domainIsPure(service),
                                ArchitectureRules.applicationDependsOnNoAdapterOrFramework(service),
                                ArchitectureRules.inboundAdaptersOnlyCallUseCases(service),
                                ArchitectureRules.adapterKindsAreIndependent(service),
                                ArchitectureRules.onlyTheCompositionRootNamesAdapters(service),
                                ArchitectureRules.outboundAdaptersImplementPorts(service),
                                ArchitectureRules.declaredPortsAreImplemented(service, PRODUCTION),
                                ArchitectureRules.theCompositionRootOnlyWires(service),
                                ArchitectureRules.everyClassBelongsToALayer(service))
                        .map(ProductionArchitectureTest::test));
        // A pending service must still be wholly unlayered, so a refactored one cannot stay exempt.
        Stream<DynamicTest> ratchet = PENDING_REFACTOR.stream()
                .sorted()
                .map(service -> DynamicTest.dynamicTest(
                        service + " has no layer yet",
                        () -> assertThat(PRODUCTION.stream()
                                        .map(JavaClass::getPackageName)
                                        .filter(name -> name.startsWith(service + ".")))
                                .isEmpty()));
        return Stream.concat(layered, ratchet);
    }

    @Test
    void noSourceDirectoryIsAnEmptyLayer() {
        List<Path> roots = SourceTree.mainSourceRoots(REPOSITORY);
        assertThat(roots).hasSizeGreaterThanOrEqualTo(SERVICES.size() + SHARED.size());
        for (Path root : roots) {
            assertThat(SourceTree.emptyPackages(root))
                    .as("empty packages under %s", root)
                    .isEmpty();
        }
    }
}
