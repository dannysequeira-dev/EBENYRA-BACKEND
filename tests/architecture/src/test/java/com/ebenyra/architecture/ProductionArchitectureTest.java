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
            "com.ebenyra.reconciliation", Profile.MODERATE_DDD,
            "com.ebenyra.recoverycontrol", Profile.MODERATE_DDD);

    /** The shared modules, by repository path, with the package each one owns. */
    private static final Map<String, String> SHARED_MODULES = Map.of(
            "common/java/common-domain", "com.ebenyra.common.domain",
            "common/java/common-application", "com.ebenyra.common.application",
            "common/java/common-recovery-trust", "com.ebenyra.common.recoverytrust",
            "infrastructure/platform/java", "com.ebenyra.infrastructure.platform",
            "infrastructure/dataaccess/java", "com.ebenyra.infrastructure.dataaccess",
            "infrastructure/outbox/java", "com.ebenyra.infrastructure.outbox",
            "infrastructure/recovery-admission/java", "com.ebenyra.infrastructure.recoveryadmission");

    private static final List<String> SHARED =
            SHARED_MODULES.values().stream().sorted().toList();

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
        List<String> owners =
                Stream.concat(services().stream(), SHARED.stream()).toList();
        Stream<ArchRule> global = Stream.of(
                ArchitectureRules.everyClassHasAnOwner("com.ebenyra", owners),
                ArchitectureRules.packagesAreFreeOfCycles("com.ebenyra"),
                ArchitectureRules.noPlaceholderTypes("com.ebenyra"),
                // What domain and application layers may use is plain Java.
                ArchitectureRules.isFrameworkFree("com.ebenyra.common.domain"),
                ArchitectureRules.isFrameworkFree("com.ebenyra.common.application", "com.ebenyra.common.domain.."),
                ArchitectureRules.isFrameworkFree("com.ebenyra.common.recoverytrust", "com.ebenyra.common.domain.."));
        Stream<ArchRule> shared = SHARED.stream()
                .flatMap(library -> Stream.of(
                        ArchitectureRules.sharedCodeDependsOnNoService(library, services()),
                        ArchitectureRules.sharedCodeOwnsNoBusinessConcept(library)));
        Stream<ArchRule> isolation =
                services().stream().map(service -> ArchitectureRules.servicesDoNotImportEachOther(service, services()));
        return Stream.of(global, shared, isolation).flatMap(rules -> rules).map(ProductionArchitectureTest::test);
    }

    @TestFactory
    Stream<DynamicTest> layerRulesHoldForEveryService() {
        return services().stream()
                .flatMap(service -> Stream.of(
                                ArchitectureRules.domainIsPure(service),
                                ArchitectureRules.applicationDependsOnNoAdapterOrFramework(service),
                                ArchitectureRules.inboundAdaptersOnlyCallUseCases(service),
                                ArchitectureRules.adapterKindsAreIndependent(service),
                                ArchitectureRules.onlyTheCompositionRootNamesAdapters(service),
                                ArchitectureRules.outboundAdaptersImplementPorts(service),
                                ArchitectureRules.declaredPortsAreImplemented(service, PRODUCTION),
                                ArchitectureRules.theCompositionRootOnlyWires(service),
                                ArchitectureRules.admissionIsNotDecidedInTheDomain(service),
                                ArchitectureRules.theEntryPointOnlyStarts(service),
                                ArchitectureRules.routineSchedulingNeverReachesRecovery(service),
                                ArchitectureRules.everyClassBelongsToALayer(service))
                        .map(ProductionArchitectureTest::test));
    }

    @Test
    void remoteAdaptersRefuseOpenTransactions() {
        for (String service : services()) {
            ArchitectureRules.remoteAdaptersRefuseOpenTransactions(service).check(PRODUCTION);
        }
    }

    @Test
    void sharedRemoteMechanismsRefuseOpenTransactions() {
        ArchitectureRules.sharedRemoteMechanismsRefuseOpenTransactions("com.ebenyra.infrastructure..")
                .check(PRODUCTION);
    }

    /** A source outside the owned packages would never be imported, so no rule would see it. */
    @Test
    void everySourceFileIsWhereTheRulesLook() {
        for (Path root : SourceTree.mainSourceRoots(REPOSITORY)) {
            assertThat(SourceTree.sourcesOutside(root, Path.of("com", "ebenyra")))
                    .as("sources under %s outside com.ebenyra", root)
                    .isEmpty();
        }
        assertThat(SourceTree.sharedModules(REPOSITORY))
                .as("every shared module is registered, and no other module hides below common or infrastructure")
                .containsExactlyElementsOf(
                        SHARED_MODULES.keySet().stream().sorted().toList());
        assertThat(SourceTree.nestedModules(REPOSITORY.resolve("services")))
                .as("modules nested below services would be invisible")
                .isEmpty();
    }

    /** The gate must judge the code in this tree, never an artifact installed earlier. */
    @Test
    void everyImportedClassComesFromThisBuild() {
        assertThat(PRODUCTION.stream()
                        .flatMap(type -> type.getSource().stream())
                        .map(source -> source.getUri().toString())
                        .filter(uri -> uri.contains("/.m2/") || !uri.contains("/target/")))
                .isEmpty();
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
