package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * The mandatory gate over the compiled production classes of every module. Which services and shared modules exist, and
 * which layout each has, comes from the {@link Registry}; which modules exist on disk comes from the {@link Reactor}.
 */
class ProductionArchitectureTest {

    private static final Path REPOSITORY = Path.of("..", "..");

    private static final Registry REGISTRY = Registry.of(REPOSITORY);

    private static final List<String> SHARED = REGISTRY.sharedModules().stream()
            .map(Registry.SharedModule::packageName)
            .sorted()
            .toList();

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ebenyra");

    private static List<String> services() {
        return REGISTRY.materialized().stream()
                .map(Registry.Service::rootPackage)
                .sorted()
                .toList();
    }

    private static DynamicTest test(ArchRule rule) {
        return DynamicTest.dynamicTest(rule.getDescription(), () -> rule.check(PRODUCTION));
    }

    @Test
    void theRegistryAndTheReactorDescribeTheSameModules() {
        assertThat(REGISTRY.violations()).as("service registry").isEmpty();
        assertThat(Reactor.violations(REPOSITORY, REGISTRY)).as("reactor").isEmpty();
        assertThat(SourceTree.servicesWithCode(REPOSITORY))
                .as("every service directory with code is registered, and every registered one has code")
                .containsExactlyElementsOf(REGISTRY.materialized().stream()
                        .map(Registry.Service::name)
                        .sorted()
                        .toList());
    }

    /** Guards against a gate that passes because it looked at nothing. */
    @Test
    void theGateInspectsEveryRegisteredModule() {
        List<String> origins = PRODUCTION.stream()
                .flatMap(type -> type.getSource().stream())
                .map(source -> source.getUri().toString())
                .toList();
        for (Registry.RegisteredModule module : REGISTRY.modules()) {
            assertThat(origins)
                    .as("classes of %s on the classpath of the gate", module.path())
                    .anyMatch(uri -> uri.contains("/" + module.path() + "/target/"));
        }
        List<String> applications = PRODUCTION.stream()
                .filter(type -> type.isAnnotatedWith("org.springframework.boot.autoconfigure.SpringBootApplication"))
                .map(JavaClass::getPackageName)
                .sorted()
                .toList();
        assertThat(applications)
                .containsExactlyElementsOf(REGISTRY.materialized().stream()
                        .map(service -> service.rootPackage() + (service.modular() ? ".container" : ""))
                        .sorted()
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
                ArchitectureRules.isFrameworkFree("com.ebenyra.common.recoverytrust", "com.ebenyra.common.domain.."),
                ArchitectureRules.reachesNoJdkEscape("com.ebenyra.common.domain"),
                ArchitectureRules.reachesNoJdkEscape("com.ebenyra.common.application"),
                ArchitectureRules.reachesNoJdkEscape("com.ebenyra.common.recoverytrust"),
                ArchitectureRules.holdsNoSecrets("com.ebenyra.common.recoverytrust"));
        Stream<ArchRule> shared = SHARED.stream()
                .flatMap(library -> Stream.of(
                        ArchitectureRules.sharedCodeDependsOnNoService(library, services()),
                        ArchitectureRules.sharedCodeOwnsNoBusinessConcept(library)));
        return Stream.of(global, shared).flatMap(rules -> rules).map(ProductionArchitectureTest::test);
    }

    /** Whatever the layout. */
    @TestFactory
    Stream<DynamicTest> crossCuttingRulesHoldForEveryService() {
        return REGISTRY.materialized().stream()
                .flatMap(service -> Stream.of(
                                ArchitectureRules.servicesDoNotImportEachOther(service.rootPackage(), services()),
                                ArchitectureRules.routineSchedulingNeverReachesRecovery(service.rootPackage()),
                                ArchitectureRules.schedulersLiveInSchedulingPackages(service.rootPackage()),
                                ArchitectureRules.persistenceFollowsTheRegistry(
                                        service.rootPackage(), service.ormFirst()))
                        .map(ProductionArchitectureTest::test));
    }

    /** The package rules of the legacy Rich layout and of the other profiles. */
    @TestFactory
    Stream<DynamicTest> layerRulesHoldForEveryPackageLayoutService() {
        return REGISTRY.materialized().stream()
                .filter(service -> !service.modular())
                .map(Registry.Service::rootPackage)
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
                                ArchitectureRules.remoteAdaptersRefuseOpenTransactions(service),
                                ArchitectureRules.everyClassBelongsToALayer(service))
                        .map(ProductionArchitectureTest::test));
    }

    /** Empty until a service is migrated; the fixtures of {@link ModularRuleDetectionTest} prove the rules. */
    @TestFactory
    Stream<DynamicTest> modularRulesHoldForEveryModularService() {
        return REGISTRY.materialized().stream()
                .filter(Registry.Service::modular)
                .flatMap(service -> ModularRules.all(
                                service.rootPackage(),
                                service.moduleKinds(),
                                "transactions".equals(service.name()),
                                PRODUCTION)
                        .stream()
                        .map(ProductionArchitectureTest::test));
    }

    /** The scheduling rule passes on nothing for a service without a scheduler, never for one that has one. */
    @Test
    void theSchedulingRuleSelectsTheSchedulersOfEveryServiceThatHasThem() {
        List<String> scheduling = services().stream()
                .filter(service -> PRODUCTION.stream()
                        .anyMatch(type ->
                                type.getPackageName().startsWith(service + ".") && ArchitectureRules.schedules(type)))
                .toList();
        assertThat(scheduling).contains("com.ebenyra.reconciliation", "com.ebenyra.transactions");
        for (String service : scheduling) {
            DescribedPredicate<JavaClass> selected =
                    JavaClass.Predicates.resideInAnyPackage(ArchitectureRules.schedulingPackages(service));
            assertThat(PRODUCTION.stream().filter(selected))
                    .as("classes of %s that the scheduling rule selects", service)
                    .isNotEmpty();
        }
    }

    @Test
    void sharedRemoteMechanismsRefuseOpenTransactions() {
        ArchitectureRules.sharedRemoteMechanismsRefuseOpenTransactions("com.ebenyra.infrastructure..")
                .check(PRODUCTION);
    }

    /** A source outside the package of its module would be judged by the rules of another, or by none. */
    @Test
    void everySourceFileIsWhereTheRulesLook() {
        for (Registry.RegisteredModule module : REGISTRY.modules()) {
            Path root = REPOSITORY.resolve(module.path()).resolve("src/main/java");
            assertThat(Files.isDirectory(root))
                    .as("production sources of %s", module.path())
                    .isTrue();
            assertThat(SourceTree.sourcesOutside(
                            root, Path.of(module.packageName().replace('.', '/'))))
                    .as("sources of %s outside %s", module.path(), module.packageName())
                    .isEmpty();
        }
    }

    /**
     * A class is judged by its declared package, so it must be compiled by the module that owns that package. Read from
     * the output of each module, where two modules that declare the same class cannot hide one another.
     */
    @Test
    void everyCompiledClassBelongsToThePackageOfItsModule() {
        for (Registry.RegisteredModule module : REGISTRY.modules()) {
            Path classes = REPOSITORY.resolve(module.path()).resolve("target/classes");
            Path packageDirectory = Path.of(module.packageName().replace('.', '/'));
            assertThat(classes.resolve(packageDirectory))
                    .as("compiled classes of %s", module.path())
                    .isDirectory();
            assertThat(SourceTree.classesOutside(classes, packageDirectory))
                    .as("classes of %s outside %s", module.path(), module.packageName())
                    .isEmpty();
        }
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
        assertThat(roots).hasSize(REGISTRY.modules().size());
        for (Path root : roots) {
            assertThat(SourceTree.emptyPackages(root))
                    .as("empty packages under %s", root)
                    .isEmpty();
        }
    }
}
