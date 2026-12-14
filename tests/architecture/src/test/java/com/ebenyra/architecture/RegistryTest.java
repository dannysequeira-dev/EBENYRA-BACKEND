package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Controlled violations of the registry and of the agreement between registry, reactor and files. */
class RegistryTest {

    private static final String RICH = "rich-ddd-hexagonal";
    private static final String MODERATE = "moderate-or-light-ddd-hexagonal";

    private static String service(String name, String profile, String state, String audit, String... modules) {
        return """
                {"name": "%s", "profile": "%s", "persistence": "jdbc", "state_at_audit": "%s",
                 "layout_state": "%s", "modules": [%s]}""".formatted(name, profile, audit, state, String.join(",", modules));
    }

    private static String module(String path, String kind) {
        return "{\"path\": \"%s\", \"kind\": \"%s\"}".formatted(path, kind);
    }

    private static String shared(String path, String kind, String packageName) {
        return "{\"path\": \"%s\", \"kind\": \"%s\", \"package\": \"%s\"}".formatted(path, kind, packageName);
    }

    private static String registry(int version, List<String> shared, String... services) {
        return """
                {"schema_version": %d, "shared_modules": [%s], "services": [%s]}""".formatted(version, String.join(",", shared), String.join(",", services));
    }

    /** Stands for the allowlist during the migration, so that the legacy rules stay proven now that it is empty. */
    private static final Set<String> AUDITED = Set.of("transactions");

    private static List<String> violations(String... services) {
        return Registry.parse(registry(3, List.of(), services)).violations(AUDITED);
    }

    private static String single(String name) {
        return module("services/" + name, "service");
    }

    private static String[] modular(String name, String... kinds) {
        return Stream.of(kinds)
                .map(kind -> module("services/" + name + "/" + name + "-" + kind, kind))
                .toArray(String[]::new);
    }

    static Stream<Arguments> inconsistentServices() {
        return Stream.of(
                Arguments.of(
                        "may keep the legacy Rich layout",
                        service("wallet", RICH, Registry.LEGACY, "existing", single("wallet"))),
                Arguments.of(
                        "may keep the legacy Rich layout",
                        service("ledger", RICH, Registry.LEGACY, "existing", single("ledger"))),
                Arguments.of(
                        "may keep the legacy Rich layout",
                        service("pricing-engine", RICH, Registry.LEGACY, "existing", single("pricing-engine"))),
                Arguments.of(
                        "can never be legacy",
                        service("transactions", RICH, Registry.LEGACY, "not-materialized", single("transactions"))),
                Arguments.of(
                        "cannot be legacy Rich",
                        service("transactions", MODERATE, Registry.LEGACY, "existing", single("transactions"))),
                Arguments.of(
                        "is a Rich service",
                        service("cashier", RICH, Registry.NATIVE, "not-materialized", single("cashier"))),
                Arguments.of(
                        "takes no Rich modules",
                        service(
                                "reporting",
                                MODERATE,
                                Registry.MODULAR,
                                "existing",
                                modular("reporting", "domain-core", "domain-service", "container"))),
                Arguments.of(
                        "has no container module",
                        service(
                                "cashier",
                                RICH,
                                Registry.MODULAR,
                                "existing",
                                modular("cashier", "domain-core", "domain-service"))),
                Arguments.of(
                        "unknown kind saga",
                        service("cashier", RICH, Registry.MODULAR, "existing", modular("cashier", "saga"))),
                Arguments.of(
                        "outside services/cashier",
                        service(
                                "cashier",
                                RICH,
                                Registry.MODULAR,
                                "existing",
                                module("services/wallet/x", "container"))),
                Arguments.of(
                        "exactly one module",
                        service("transactions", RICH, Registry.LEGACY, "existing", single("reconciliation"))),
                Arguments.of(
                        "remove it from MAY_BE_LEGACY",
                        service(
                                "transactions",
                                RICH,
                                Registry.MODULAR,
                                "existing",
                                modular("transactions", "domain-core", "domain-service", "container"))),
                Arguments.of(
                        "unknown layout_state",
                        service("transactions", RICH, "flat", "existing", single("transactions"))),
                Arguments.of("only one of", service("transactions", RICH, Registry.LEGACY, "existing")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inconsistentServices")
    void anInconsistentServiceIsNamed(String problem, String service) {
        assertThat(violations(service)).anyMatch(violation -> violation.contains(problem));
    }

    @Test
    void aSoundRegistryIsAccepted() {
        assertThat(Registry.parse(registry(
                                3,
                                List.of(shared(
                                        "common/java/common-domain", "common-domain", "com.ebenyra.common.domain")),
                                service("transactions", RICH, Registry.LEGACY, "legacy", single("transactions")),
                                service(
                                        "reconciliation",
                                        MODERATE,
                                        Registry.NATIVE,
                                        "existing",
                                        single("reconciliation")),
                                service(
                                        "cashier",
                                        RICH,
                                        Registry.MODULAR,
                                        "not-materialized",
                                        modular("cashier", "domain-core", "domain-service", "container")),
                                "{\"name\": \"planned\", \"profile\": \"" + RICH + "\"}"))
                        .violations(AUDITED))
                .isEmpty();
    }

    @Test
    void aWrongSchemaADuplicateAndAMisplacedSharedModuleAreNamed() {
        String transactions = service("transactions", RICH, Registry.LEGACY, "legacy", single("transactions"));
        List<String> violations = Registry.parse(registry(
                        2,
                        List.of(
                                shared("libs/money", "common-domain", "com.ebenyra.money"),
                                shared("common/java/common-domain", "library", "com.ebenyra.common.domain")),
                        transactions,
                        transactions))
                .violations(AUDITED);

        assertThat(violations)
                .anyMatch(violation -> violation.startsWith("schema_version is 2"))
                .contains("service listed twice: transactions", "module path listed twice: services/transactions")
                .contains("common-domain must live below common/: libs/money")
                .anyMatch(violation -> violation.startsWith("common-domain must own a package"))
                .anyMatch(violation -> violation.startsWith("shared module of unknown kind"));
    }

    @Test
    void noServiceMayReturnToTheLegacyLayout() {
        assertThat(Registry.MAY_BE_LEGACY).isEmpty();
        for (String name : List.of("wallet", "ledger", "transactions")) {
            Registry legacy = Registry.parse(
                    registry(3, List.of(), service(name, RICH, Registry.LEGACY, "existing", single(name))));

            assertThat(legacy.violations())
                    .containsExactly(name + " is not one of the audited services that may keep the legacy Rich layout");
        }
    }

    /** The services that ADR-027 makes ORM-first. Changing the set takes an accepted ADR, not a registry edit. */
    private static final List<String> ORM_FIRST = List.of("S01", "S03", "S06", "S10", "S15");

    private static List<String> ormFirstIds(String json) {
        List<String> ids = new ArrayList<>();
        for (JsonNode service : JsonMapper.builder().build().readTree(json).path("services")) {
            if (service.get("persistence").asString().startsWith("orm-first")) {
                ids.add(service.get("id").asString());
            }
        }
        return ids;
    }

    @Test
    void theOrmFirstServicesAreThoseOfAdr027() throws IOException {
        assertThat(ormFirstIds(Files.readString(Path.of("..", "..", "docs/architecture/service-profiles.json"))))
                .containsExactlyElementsOf(ORM_FIRST);
    }

    @Test
    void anotherOrmFirstServiceIsNoticed() {
        String json = """
                {"services": [{"id": "S01", "persistence": "orm-first-hybrid-permitted"},
                              {"id": "S24", "persistence": "orm-first-hybrid-permitted"},
                              {"id": "S25", "persistence": "jdbc"}]}""";

        assertThat(ormFirstIds(json)).containsExactly("S01", "S24").isNotEqualTo(ORM_FIRST);
    }

    // ---- reactor against registry and files ----

    private static void pom(Path directory, String artifact, String packaging, String... modules) throws IOException {
        Files.createDirectories(directory);
        StringBuilder list = new StringBuilder();
        for (String module : modules) {
            list.append("<module>").append(module).append("</module>");
        }
        Files.writeString(
                directory.resolve("pom.xml"),
                "<project><artifactId>%s</artifactId><packaging>%s</packaging><modules>%s</modules></project>"
                        .formatted(artifact, packaging, list));
    }

    private static void source(Path module) throws IOException {
        Path directory = Files.createDirectories(module.resolve("src/main/java"));
        Files.writeString(directory.resolve("Real.java"), "class Real {}");
    }

    private static Registry modularCashier(String... kinds) {
        return Registry.parse(registry(
                3,
                List.of(),
                service("cashier", RICH, Registry.MODULAR, "not-materialized", modular("cashier", kinds))));
    }

    private static final String[] MANDATORY = {"domain-core", "domain-service", "container"};

    /** A modular service below an aggregator, with its parents and a test module. */
    private static void repository(Path root, String... kinds) throws IOException {
        pom(root, "root", "pom", "build/pure", "services/cashier", "tests/gate");
        pom(root.resolve("build/pure"), "pure", "pom");
        pom(root.resolve("tests/gate"), "gate", "jar");
        List<String> children = new ArrayList<>();
        for (String kind : kinds) {
            children.add("cashier-" + kind);
            pom(root.resolve("services/cashier/cashier-" + kind), kind, "jar");
            source(root.resolve("services/cashier/cashier-" + kind));
        }
        pom(root.resolve("services/cashier"), "cashier-service", "pom", children.toArray(String[]::new));
    }

    @Test
    void anAgreeingRepositoryIsAccepted(@TempDir Path root) throws IOException {
        repository(root, MANDATORY);
        // Build output is not a module.
        pom(root.resolve("target/copy"), "copy", "jar");

        assertThat(Reactor.violations(root, modularCashier(MANDATORY))).isEmpty();
        assertThat(SourceTree.servicesWithCode(root)).containsExactly("cashier");
        assertThat(SourceTree.mainSourceRoots(root)).hasSize(MANDATORY.length);
    }

    @Test
    void anUnregisteredNestedModuleIsNamed(@TempDir Path root) throws IOException {
        repository(root, "domain-core", "domain-service", "container", "dataaccess");

        assertThat(Reactor.violations(root, modularCashier(MANDATORY)))
                .containsExactly("unregistered module in the reactor: services/cashier/cashier-dataaccess");
    }

    @Test
    void aRegisteredModuleThatTheReactorLacksIsNamed(@TempDir Path root) throws IOException {
        repository(root, MANDATORY);

        assertThat(Reactor.violations(root, modularCashier("domain-core", "domain-service", "container", "messaging")))
                .containsExactly("registered module is not in the reactor: services/cashier/cashier-messaging");
    }

    @Test
    void aPomOutsideTheReactorAndCodeInAParentOrTestModuleAreNamed(@TempDir Path root) throws IOException {
        repository(root, MANDATORY);
        pom(root.resolve("services/cashier/orphan"), "orphan", "jar");
        source(root.resolve("build/pure"));
        source(root.resolve("tests/gate"));

        assertThat(Reactor.violations(root, modularCashier(MANDATORY)))
                .containsExactlyInAnyOrder(
                        "POM outside the reactor: services/cashier/orphan",
                        "a parent or aggregator holds production sources: build/pure",
                        "a test module holds production sources: tests/gate");
    }
}
