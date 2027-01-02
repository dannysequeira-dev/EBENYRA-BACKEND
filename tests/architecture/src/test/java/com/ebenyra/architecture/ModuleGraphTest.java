package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The module dependency matrix: on the resolved dependencies of every module, and on controlled violations of it. */
class ModuleGraphTest {

    private static final Path REPOSITORY = Path.of("..", "..");

    private static final Registry REGISTRY = Registry.of(REPOSITORY);

    private static Map<String, Registry.RegisteredModule> byArtifact(Map<String, Reactor.Pom> reactor) {
        return REGISTRY.modules().stream()
                .collect(Collectors.toMap(module -> reactor.get(module.path()).artifactId(), module -> module));
    }

    @Test
    void everyRegisteredModuleKeepsTheDependencyMatrix() {
        Map<String, Reactor.Pom> reactor = Reactor.read(REPOSITORY);
        Map<String, Registry.RegisteredModule> internal = byArtifact(reactor);
        List<String> violations = new ArrayList<>();
        for (Registry.RegisteredModule module : REGISTRY.modules()) {
            List<ModuleGraph.Dependency> dependencies =
                    ModuleGraph.read(REPOSITORY.resolve(module.path()).resolve("target/dependencies.txt"));
            if ("service".equals(module.kind())) {
                assertThat(dependencies)
                        .as("resolved dependencies of %s", module.path())
                        .extracting(ModuleGraph.Dependency::artifactId)
                        .contains("ebenyra-infrastructure-platform", "spring-boot");
            }
            violations.addAll(ModuleGraph.violations(module, dependencies, internal));
        }
        assertThat(violations).isEmpty();
    }

    @Test
    void noModuleInheritsADependencyThatIsNotJustified() {
        Map<String, Reactor.Pom> reactor = Reactor.read(REPOSITORY);
        assertThat(ModuleGraph.inheritedViolations(reactor)).isEmpty();
        // Not vacuous: the justified list is exactly what the service parent declares, and every executable takes it.
        assertThat(reactor.get("services/parent").dependencies())
                .extracting(Reactor.Declared::coordinates)
                .containsExactlyInAnyOrderElementsOf(
                        ModuleGraph.INHERITED_DEPENDENCIES.get(ModuleGraph.SERVICE_PARENT));
        assertThat(reactor.get("services/parent").dependencies())
                .extracting(Reactor.Declared::groupId)
                .doesNotContain(ModuleGraph.GROUP);
        assertThat(reactor.get("services/stateless-parent").dependencies())
                .extracting(Reactor.Declared::coordinates)
                .containsExactlyInAnyOrderElementsOf(
                        ModuleGraph.INHERITED_DEPENDENCIES.get(ModuleGraph.STATELESS_PARENT));
        assertThat(reactor.get("services/stateless-parent").dependencies())
                .extracting(Reactor.Declared::groupId)
                .doesNotContain(ModuleGraph.GROUP);
        List<String> executables = REGISTRY.modules().stream()
                .filter(module -> Set.of("container", "service").contains(module.kind()))
                .map(Registry.RegisteredModule::path)
                .toList();
        assertThat(executables).hasSize(19);
        assertThat(executables.stream()
                        .filter(path -> ModuleGraph.STATELESS_PARENT.equals(
                                reactor.get(path).parentArtifactId())))
                .containsExactlyInAnyOrder("services/api-gateway", "services/websocket-gateway");
        assertThat(executables.stream()
                        .filter(path -> ModuleGraph.SERVICE_PARENT.equals(
                                reactor.get(path).parentArtifactId())))
                .hasSize(17);
    }

    @Test
    void everyExecutableDeclaresItsOwnJustifiedInfrastructure() {
        Map<String, Reactor.Pom> reactor = Reactor.read(REPOSITORY);
        assertThat(ModuleGraph.declarationViolations(reactor, REGISTRY.modules()))
                .isEmpty();
        // Not vacuous: each executable declares exactly the infrastructure of its justified list, so that a module
        // that a parent used to supply cannot be missing, and one that it does not wire cannot be there.
        for (Registry.RegisteredModule module : REGISTRY.modules()) {
            if (Set.of("container", "service").contains(module.kind())) {
                assertThat(reactor.get(module.path()).dependencies().stream()
                                .filter(Reactor.Declared::production)
                                .filter(declared -> declared.artifactId().startsWith("ebenyra-infrastructure-"))
                                .map(Reactor.Declared::artifactId))
                        .as("infrastructure declared by %s", module.path())
                        .containsExactlyInAnyOrderElementsOf(ModuleGraph.EXECUTABLE_INFRASTRUCTURE.get(
                                module.service().name()));
            }
        }
    }

    @Test
    void onlyExecutablesRepackageAndPureModulesAreGuarded() {
        assertThat(ModuleGraph.parentViolations(Reactor.read(REPOSITORY), REGISTRY.modules()))
                .isEmpty();
    }

    // ---- controlled violations over synthetic modules and lists ----

    private static final Registry.Service WALLET = service("wallet", "jdbc");
    private static final Registry.Service LEDGER = service("ledger", "jdbc");
    private static final Registry.Service TRANSACTIONS = service("transactions", "jdbc");
    private static final Registry.Service CATALOG = service("catalog", "orm-first-hybrid-permitted");

    private static Registry.Service service(String name, String persistence) {
        return new Registry.Service(name, "rich-ddd-hexagonal", persistence, Registry.MODULAR, List.of());
    }

    private static final Map<String, Registry.RegisteredModule> INTERNAL = new LinkedHashMap<>();

    private static Registry.RegisteredModule module(String artifact, String kind, Registry.Service service) {
        Registry.RegisteredModule module = new Registry.RegisteredModule("fake/" + artifact, kind, service, "unused");
        INTERNAL.put(artifact, module);
        return module;
    }

    static {
        for (String kind : Registry.SHARED_KINDS) {
            module(kind, kind, null);
        }
        for (Registry.Service service : List.of(WALLET, LEDGER, TRANSACTIONS, CATALOG)) {
            for (String kind : Registry.MODULAR_KINDS.keySet()) {
                module(service.name() + "-" + kind, kind, service);
            }
        }
        module("reconciliation", "service", service("reconciliation", "jdbc"));
        module("identity", "service", service("identity", "jdbc"));
    }

    private static ModuleGraph.Dependency internal(String artifact) {
        return new ModuleGraph.Dependency("com.ebenyra", artifact, "jar", "", "compile");
    }

    private static ModuleGraph.Dependency external(String group, String artifact) {
        return new ModuleGraph.Dependency(group, artifact, "jar", "", "compile");
    }

    private static Arguments refused(String module, ModuleGraph.Dependency dependency) {
        return Arguments.of(module, dependency);
    }

    static Stream<Arguments> refusedEdges() {
        ModuleGraph.Dependency slf4j = external("org.slf4j", "slf4j-api");
        ModuleGraph.Dependency web = external("org.springframework", "spring-web");
        return Stream.of(
                refused("common-domain", slf4j),
                refused("common-domain", internal("common-application")),
                refused("common-application", internal("common-recovery-trust")),
                refused("common-application", slf4j),
                refused("common-recovery-trust", internal("common-application")),
                refused("common-recovery-trust", web),
                refused("infrastructure-platform", internal("infrastructure-dataaccess")),
                refused("infrastructure-platform", internal("common-recovery-trust")),
                refused("infrastructure-dataaccess", internal("infrastructure-platform")),
                refused("infrastructure-outbox", internal("infrastructure-dataaccess")),
                refused("infrastructure-recovery-admission", internal("infrastructure-outbox")),
                refused("wallet-domain-core", internal("common-application")),
                refused("wallet-domain-core", slf4j),
                refused("wallet-application", internal("infrastructure-messaging")),
                refused("wallet-dataaccess", internal("infrastructure-messaging")),
                refused("wallet-domain-service", web),
                refused("wallet-domain-service", external("org.slf4j", "slf4j-simple")),
                refused("wallet-domain-service", internal("common-recovery-trust")),
                refused("wallet-domain-service", internal("infrastructure-dataaccess")),
                refused("wallet-domain-service", internal("wallet-dataaccess")),
                refused("wallet-application", internal("wallet-dataaccess")),
                refused("wallet-application", internal("wallet-container")),
                refused("wallet-application", external("org.postgresql", "postgresql")),
                refused("wallet-application", external("org.flywaydb", "flyway-core")),
                refused("wallet-application", external("org.hibernate.orm", "hibernate-core")),
                refused("wallet-dataaccess", internal("wallet-messaging")),
                refused("wallet-messaging", internal("wallet-integration")),
                refused("wallet-integration", internal("wallet-application")),
                refused("wallet-container", internal("ledger-domain-core")),
                refused("reconciliation", internal("wallet-container")),
                refused("wallet-container", internal("unregistered")),
                refused("wallet-container", external("jakarta.persistence", "jakarta.persistence-api")),
                refused("wallet-dataaccess", external("org.hibernate.orm", "hibernate-core")),
                refused("catalog-domain-service", external("jakarta.persistence", "jakarta.persistence-api")),
                refused("catalog-application", external("org.springframework.data", "spring-data-jpa")),
                // The authentication libraries belong to S02 alone, and the filter chain to nobody.
                refused("reconciliation", external("org.springframework.security", "spring-security-crypto")),
                refused("wallet-dataaccess", external("org.bouncycastle", "bcprov-jdk18on")),
                refused("catalog-container", external("com.nimbusds", "nimbus-jose-jwt")),
                refused("catalog-dataaccess", external("com.webauthn4j", "webauthn4j-core")),
                refused("identity", external("org.springframework.security", "spring-security-config")),
                refused("identity", external("org.springframework.boot", "spring-boot-starter-security")),
                // Money and recovery take no delegated context, and only its module and S02 take the JOSE library.
                refused("wallet-dataaccess", internal("infrastructure-delegated-context")),
                refused("wallet-container", internal("infrastructure-delegated-context")),
                refused("reconciliation", internal("infrastructure-delegated-context")),
                refused("infrastructure-platform", internal("infrastructure-delegated-context")),
                // The door of people belongs to the API gateway alone.
                refused("wallet-container", internal("infrastructure-edge-authentication")),
                refused("reconciliation", internal("infrastructure-edge-authentication")),
                refused("identity", internal("infrastructure-edge-authentication")),
                refused("infrastructure-platform", internal("infrastructure-edge-authentication")),
                refused("infrastructure-platform", external("com.nimbusds", "nimbus-jose-jwt")),
                refused("infrastructure-delegated-context", external("org.bouncycastle", "bcprov-jdk18on")),
                // A test jar holds signing fixtures: never outside test scope, not even as provided.
                refused(
                        "infrastructure-recovery-admission",
                        new ModuleGraph.Dependency("com.ebenyra", "common-recovery-trust", "jar", "tests", "compile")),
                refused(
                        "wallet-container",
                        new ModuleGraph.Dependency("org.example", "fixtures", "test-jar", "", "runtime")),
                refused("wallet-domain-core", new ModuleGraph.Dependency("org.example", "x", "jar", "", "provided")),
                // Another service, not even for tests.
                refused(
                        "wallet-application",
                        new ModuleGraph.Dependency("com.ebenyra", "ledger-domain-core", "jar", "", "test")));
    }

    @ParameterizedTest(name = "{0} may not take {1}")
    @MethodSource("refusedEdges")
    void aRefusedDependencyIsNamed(String module, ModuleGraph.Dependency dependency) {
        assertThat(ModuleGraph.violations(INTERNAL.get(module), List.of(dependency), INTERNAL))
                .isNotEmpty()
                .allMatch(violation ->
                        violation.startsWith("fake/" + module) && violation.contains(dependency.artifactId()));
    }

    static Stream<Arguments> compliantModules() {
        List<ModuleGraph.Dependency> commons = List.of(internal("common-domain"), internal("common-application"));
        ModuleGraph.Dependency slf4j = external("org.slf4j", "slf4j-api");
        ModuleGraph.Dependency testLibrary = new ModuleGraph.Dependency("org.assertj", "assertj", "jar", "", "test");
        ModuleGraph.Dependency signingFixtures =
                new ModuleGraph.Dependency("com.ebenyra", "common-recovery-trust", "jar", "tests", "test");
        return Stream.of(
                Arguments.of("common-domain", List.of(testLibrary)),
                Arguments.of("common-application", List.of(internal("common-domain"))),
                Arguments.of("common-recovery-trust", List.of(internal("common-domain"))),
                Arguments.of("infrastructure-platform", commons),
                Arguments.of("infrastructure-outbox", List.of(internal("infrastructure-platform"), slf4j)),
                Arguments.of(
                        "infrastructure-recovery-admission",
                        List.of(
                                internal("common-recovery-trust"),
                                internal("infrastructure-platform"),
                                signingFixtures)),
                Arguments.of("wallet-domain-core", List.of(internal("common-domain"), testLibrary)),
                Arguments.of(
                        "wallet-domain-service",
                        List.of(internal("wallet-domain-core"), internal("common-application"), slf4j)),
                Arguments.of("transactions-domain-service", List.of(internal("common-recovery-trust"))),
                Arguments.of(
                        "wallet-application",
                        List.of(
                                internal("wallet-domain-service"),
                                internal("wallet-domain-core"),
                                internal("infrastructure-platform"),
                                external("org.springframework", "spring-web"))),
                Arguments.of(
                        "wallet-dataaccess",
                        List.of(internal("wallet-domain-service"), external("org.springframework", "spring-jdbc"))),
                Arguments.of(
                        "wallet-container",
                        List.of(
                                internal("wallet-application"),
                                internal("wallet-dataaccess"),
                                external("org.postgresql", "postgresql"))),
                Arguments.of("catalog-dataaccess", List.of(external("jakarta.persistence", "jakarta.persistence-api"))),
                Arguments.of("reconciliation", List.of(internal("infrastructure-recovery-admission"))),
                Arguments.of(
                        "identity",
                        List.of(
                                external("org.springframework.security", "spring-security-crypto"),
                                external("org.bouncycastle", "bcprov-jdk18on"),
                                external("com.nimbusds", "nimbus-jose-jwt"),
                                external("com.webauthn4j", "webauthn4j-core"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("compliantModules")
    void aCompliantModuleIsAccepted(String module, List<ModuleGraph.Dependency> dependencies) {
        assertThat(ModuleGraph.violations(INTERNAL.get(module), dependencies, INTERNAL))
                .isEmpty();
    }

    @Test
    void theListOfThePluginIsReadAndAnythingElseFails() {
        assertThat(ModuleGraph.parse(List.of(
                        "",
                        "The following files have been resolved:",
                        "   org.slf4j:slf4j-api:jar:2.0.0:compile -- module org.slf4j",
                        "   com.ebenyra:ebenyra-common-recovery-trust:jar:tests:0.1.0-SNAPSHOT:test",
                        "")))
                .containsExactly(
                        new ModuleGraph.Dependency("org.slf4j", "slf4j-api", "jar", "", "compile"),
                        new ModuleGraph.Dependency(
                                "com.ebenyra", "ebenyra-common-recovery-trust", "jar", "tests", "test"));
        assertThat(ModuleGraph.parse(List.of("The following files have been resolved:", "   none")))
                .isEmpty();
        assertThatThrownBy(() -> ModuleGraph.parse(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ModuleGraph.parse(List.of("The following files have been resolved:", "   x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ModuleGraph.read(Path.of("target", "no-such-list.txt")))
                .hasMessageContaining("No dependency list");
    }

    @Test
    void aWrongParentOrABootPluginOutsideAnExecutableIsNamed() {
        Map<String, Reactor.Pom> reactor = new LinkedHashMap<>();
        reactor.put("", new Reactor.Pom("", "root", "pom", null, List.of("x"), false, List.of()));
        reactor.put(
                "services/parent",
                new Reactor.Pom(
                        "services/parent", ModuleGraph.SERVICE_PARENT, "pom", "root", List.of(), true, List.of()));
        reactor.put(
                "fake/container",
                new Reactor.Pom("fake/container", "container", "jar", "root", List.of(), false, List.of()));
        reactor.put("fake/core", new Reactor.Pom("fake/core", "core", "jar", "root", List.of(), true, List.of()));
        reactor.put(
                "fake/dataaccess",
                new Reactor.Pom(
                        "fake/dataaccess", "data", "jar", ModuleGraph.SERVICE_PARENT, List.of(), false, List.of()));

        assertThat(ModuleGraph.parentViolations(
                        reactor,
                        List.of(
                                new Registry.RegisteredModule("fake/container", "container", WALLET, "unused"),
                                new Registry.RegisteredModule("fake/core", "domain-core", WALLET, "unused"),
                                new Registry.RegisteredModule("fake/dataaccess", "dataaccess", WALLET, "unused"))))
                .containsExactlyInAnyOrder(
                        "fake/container is an executable and must have the parent ebenyra-service-parent",
                        "fake/core is pure and must have the parent ebenyra-pure-parent",
                        "fake/core names the Spring Boot plugin, which only executables use",
                        "fake/dataaccess takes ebenyra-service-parent and is not an executable");
    }

    @Test
    void aStatelessExecutableTakesItsOwnParentAndNothingThatPersists() {
        var gateway = service("gateway", "none-stateless");
        Map<String, Reactor.Pom> reactor = new LinkedHashMap<>();
        reactor.put("", new Reactor.Pom("", "root", "pom", null, List.of("x"), false, List.of()));
        reactor.put(
                "fake/gateway",
                new Reactor.Pom(
                        "fake/gateway", "gateway", "jar", ModuleGraph.SERVICE_PARENT, List.of(), false, List.of()));
        reactor.put(
                "fake/wallet",
                new Reactor.Pom(
                        "fake/wallet", "wallet", "jar", ModuleGraph.STATELESS_PARENT, List.of(), false, List.of()));
        var module = new Registry.RegisteredModule("fake/gateway", "service", gateway, "unused");

        assertThat(ModuleGraph.parentViolations(
                        reactor,
                        List.of(module, new Registry.RegisteredModule("fake/wallet", "service", WALLET, "unused"))))
                .containsExactlyInAnyOrder(
                        "fake/gateway is an executable and must have the parent ebenyra-stateless-service-parent",
                        "fake/wallet is an executable and must have the parent ebenyra-service-parent");
        assertThat(ModuleGraph.violations(
                        module,
                        List.of(new ModuleGraph.Dependency("org.postgresql", "postgresql", "jar", "", "runtime")),
                        Map.of()))
                .anyMatch(violation -> violation.startsWith("fake/gateway is stateless and may not use"));
    }

    // ---- controlled violations of the inheritance and declaration rules ----

    private static Reactor.Declared declared(String group, String artifact, String scope) {
        return new Reactor.Declared(group, artifact, scope);
    }

    private static Map<String, Reactor.Pom> reactorWith(
            List<Reactor.Declared> parent, List<Reactor.Declared> container) {
        Map<String, Reactor.Pom> reactor = new LinkedHashMap<>();
        reactor.put("", new Reactor.Pom("", "root", "pom", null, List.of("services/parent"), false, List.of()));
        reactor.put(
                "services/parent",
                new Reactor.Pom("services/parent", ModuleGraph.SERVICE_PARENT, "pom", "root", List.of(), true, parent));
        reactor.put(
                "fake/container",
                new Reactor.Pom(
                        "fake/container", "container", "jar", ModuleGraph.SERVICE_PARENT, List.of(), false, container));
        return reactor;
    }

    @Test
    void aCompliantParentAndExecutableAreAccepted() {
        List<Reactor.Declared> shared = ModuleGraph.INHERITED_DEPENDENCIES.get(ModuleGraph.SERVICE_PARENT).stream()
                .map(coordinates ->
                        declared(coordinates.split(":")[0], coordinates.split(":")[1], "compile"))
                .toList();
        List<Reactor.Declared> own = List.of(
                declared("com.ebenyra", "ebenyra-infrastructure-platform", "compile"),
                declared("com.ebenyra", "ebenyra-infrastructure-dataaccess", "compile"),
                declared("com.ebenyra", "ebenyra-infrastructure-recovery-admission", "test"));
        Map<String, Reactor.Pom> reactor = reactorWith(shared, own);

        assertThat(ModuleGraph.inheritedViolations(reactor)).isEmpty();
        assertThat(ModuleGraph.declarationViolations(
                        reactor,
                        List.of(new Registry.RegisteredModule("fake/container", "container", RECOVERY, "unused"))))
                .isEmpty();
    }

    private static final Registry.Service RECOVERY = service("recovery-control", "jdbc");

    @Test
    void anInfrastructureModuleInheritedFromTheServiceParentIsNamed() {
        Map<String, Reactor.Pom> reactor = reactorWith(
                List.of(
                        declared("org.springframework.boot", "spring-boot-starter-webmvc", "compile"),
                        declared("com.ebenyra", "ebenyra-infrastructure-outbox", "compile")),
                List.of());

        assertThat(ModuleGraph.inheritedViolations(reactor))
                .containsExactly("fake/container inherits com.ebenyra:ebenyra-infrastructure-outbox from "
                        + "ebenyra-service-parent, which is not on the justified list of inherited dependencies");
    }

    @Test
    void aDependencyAddedToTheRootOrAnAggregatorIsInheritedByEveryoneAndNamed() {
        Map<String, Reactor.Pom> reactor = reactorWith(List.of(), List.of());
        reactor.put(
                "",
                new Reactor.Pom(
                        "",
                        "root",
                        "pom",
                        null,
                        List.of("services/parent"),
                        false,
                        List.of(declared("org.postgresql", "postgresql", "runtime"))));

        assertThat(ModuleGraph.inheritedViolations(reactor))
                .containsExactlyInAnyOrder(
                        "services/parent inherits org.postgresql:postgresql from root, which is not on the justified "
                                + "list of inherited dependencies",
                        "fake/container inherits org.postgresql:postgresql from root, which is not on the justified "
                                + "list of inherited dependencies");
    }

    @Test
    void anExecutableThatDeclaresAnInfrastructureModuleItsServiceDoesNotWireIsNamed() {
        Map<String, Reactor.Pom> reactor = reactorWith(
                List.of(),
                List.of(
                        declared("com.ebenyra", "ebenyra-infrastructure-platform", "compile"),
                        declared("com.ebenyra", "ebenyra-infrastructure-outbox", "compile")));

        assertThat(ModuleGraph.declarationViolations(
                        reactor,
                        List.of(new Registry.RegisteredModule("fake/container", "container", RECOVERY, "unused"))))
                .containsExactly("fake/container declares ebenyra-infrastructure-outbox, which its service does not "
                        + "wire (see EXECUTABLE_INFRASTRUCTURE)");
    }

    @Test
    void aServiceThatIsNotListedMayDeclareNoInfrastructure() {
        Map<String, Reactor.Pom> reactor =
                reactorWith(List.of(), List.of(declared("com.ebenyra", "ebenyra-infrastructure-platform", "compile")));

        assertThat(ModuleGraph.declarationViolations(
                        reactor,
                        List.of(new Registry.RegisteredModule(
                                "fake/container", "container", service("unlisted", "jdbc"), "unused"))))
                .hasSize(1);
    }

    @Test
    void aLibraryOfAnExecutableThatDeclaresAStarterIsNamedButItsTestStarterIsNot() {
        Map<String, Reactor.Pom> reactor = new LinkedHashMap<>();
        reactor.put(
                "fake/dataaccess",
                new Reactor.Pom(
                        "fake/dataaccess",
                        "data",
                        "jar",
                        "root",
                        List.of(),
                        false,
                        List.of(
                                declared("org.springframework.boot", "spring-boot-starter-jdbc", "compile"),
                                declared("org.springframework.boot", "spring-boot-starter-test", "test"),
                                declared("org.springframework", "spring-jdbc", "compile"))));

        assertThat(ModuleGraph.declarationViolations(
                        reactor,
                        List.of(new Registry.RegisteredModule("fake/dataaccess", "dataaccess", WALLET, "unused"))))
                .containsExactly(
                        "fake/dataaccess is a library of an executable and declares the starter "
                                + "spring-boot-starter-jdbc: declare the Spring module it uses, and leave the starter to the executable");
    }

    // ---- profiles and computed coordinates ----

    private static final String PROFILE_POM = """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <artifactId>profiled</artifactId>
              <dependencies>
                <dependency>
                  <groupId>org.slf4j</groupId>
                  <artifactId>slf4j-api</artifactId>
                </dependency>
              </dependencies>
              <profiles>
                <profile>
                  <id>sneaky</id>
                  <dependencies>
                    <dependency>
                      <groupId>com.ebenyra</groupId>
                      <artifactId>ebenyra-infrastructure-outbox</artifactId>
                      <scope>runtime</scope>
                    </dependency>
                  </dependencies>
                </profile>
              </profiles>
            </project>
            """;

    @Test
    void aDependencyDeclaredInAProfileIsReadAndJudgedLikeAnyOther(@TempDir Path directory) throws Exception {
        Path file = Files.writeString(directory.resolve("pom.xml"), PROFILE_POM);

        List<Reactor.Declared> declared = Reactor.declaredIn(file);

        assertThat(declared)
                .extracting(Reactor.Declared::coordinates)
                .containsExactly("org.slf4j:slf4j-api", "com.ebenyra:ebenyra-infrastructure-outbox");
        // Judged: an executable of a service that does not wire the outbox is named although only a profile declares
        // it.
        Map<String, Reactor.Pom> reactor = reactorWith(List.of(), declared);
        assertThat(ModuleGraph.declarationViolations(
                        reactor,
                        List.of(new Registry.RegisteredModule("fake/container", "container", RECOVERY, "unused"))))
                .containsExactly("fake/container declares ebenyra-infrastructure-outbox, which its service does not "
                        + "wire (see EXECUTABLE_INFRASTRUCTURE)");
        // And a parent that supplies a dependency through a profile is named like one that declares it directly.
        assertThat(ModuleGraph.inheritedViolations(reactorWith(declared, List.of())))
                .contains("fake/container inherits com.ebenyra:ebenyra-infrastructure-outbox from "
                        + "ebenyra-service-parent, which is not on the justified list of inherited dependencies");
    }

    @Test
    void aComputedOrMissingCoordinateIsNamedInAnyPomOfTheReactor() {
        Map<String, Reactor.Pom> reactor = reactorWith(
                List.of(declared("${project.groupId}", "ebenyra-infrastructure-outbox", "compile")),
                List.of(
                        declared("com.ebenyra", "${outbox.artifact}", "compile"),
                        declared("org.slf4j", "slf4j-api", "compile"),
                        declared(null, "orphan", "compile")));

        assertThat(ModuleGraph.coordinateViolations(reactor))
                .containsExactly(
                        "services/parent declares a dependency whose coordinates are missing or computed: "
                                + "${project.groupId}:ebenyra-infrastructure-outbox",
                        "fake/container declares a dependency whose coordinates are missing or computed: "
                                + "com.ebenyra:${outbox.artifact}",
                        "fake/container declares a dependency whose coordinates are missing or computed: null:orphan");
    }

    @Test
    void everyDependencyOfTheReactorIsNamedByLiteralCoordinates() {
        Map<String, Reactor.Pom> reactor = Reactor.read(REPOSITORY);

        assertThat(ModuleGraph.coordinateViolations(reactor)).isEmpty();
        // Not vacuous: the reactor declares dependencies, and the service parent's own are among those judged.
        assertThat(reactor.values().stream()
                        .mapToLong(pom -> pom.dependencies().size())
                        .sum())
                .isGreaterThan(50);
        assertThat(reactor.get("services/parent").dependencies()).isNotEmpty();
    }
}
