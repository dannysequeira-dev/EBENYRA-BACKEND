package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    private static String service(String name, String profile, String state, String... modules) {
        return """
                {"name": "%s", "profile": "%s", "persistence": "jdbc",
                 "layout_state": "%s", "modules": [%s]}""".formatted(name, profile, state, String.join(",", modules));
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

    private static List<String> violations(String... services) {
        return Registry.parse(registry(3, List.of(), services)).violations();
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
                        "cashier is a materialized Rich service and must be modular",
                        service("cashier", RICH, Registry.NATIVE, single("cashier"))),
                Arguments.of(
                        "takes no Rich modules",
                        service(
                                "reporting",
                                MODERATE,
                                Registry.MODULAR,
                                modular("reporting", "domain-core", "domain-service", "container"))),
                Arguments.of(
                        "has no container module",
                        service(
                                "cashier",
                                RICH,
                                Registry.MODULAR,
                                modular("cashier", "domain-core", "domain-service"))),
                Arguments.of(
                        "unknown kind saga", service("cashier", RICH, Registry.MODULAR, modular("cashier", "saga"))),
                Arguments.of(
                        "outside services/cashier",
                        service("cashier", RICH, Registry.MODULAR, module("services/wallet/x", "container"))),
                Arguments.of(
                        "exactly one module",
                        service("reconciliation", MODERATE, Registry.NATIVE, single("transactions"))),
                Arguments.of("unknown layout_state", service("transactions", RICH, "flat", single("transactions"))),
                Arguments.of("only one of", service("reconciliation", MODERATE, Registry.NATIVE)));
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
                                service("reconciliation", MODERATE, Registry.NATIVE, single("reconciliation")),
                                service(
                                        "cashier",
                                        RICH,
                                        Registry.MODULAR,
                                        modular("cashier", "domain-core", "domain-service", "container")),
                                "{\"name\": \"planned\", \"profile\": \"" + RICH + "\"}"))
                        .violations())
                .isEmpty();
    }

    @Test
    void aWrongSchemaADuplicateAndAMisplacedSharedModuleAreNamed() {
        String reconciliation = service("reconciliation", MODERATE, Registry.NATIVE, single("reconciliation"));
        List<String> violations = Registry.parse(registry(
                        2,
                        List.of(
                                shared("libs/money", "common-domain", "com.ebenyra.money"),
                                shared("common/java/common-domain", "library", "com.ebenyra.common.domain")),
                        reconciliation,
                        reconciliation))
                .violations();

        assertThat(violations)
                .anyMatch(violation -> violation.startsWith("schema_version is 2"))
                .contains("service listed twice: reconciliation", "module path listed twice: services/reconciliation")
                .contains("common-domain must live below common/: libs/money")
                .anyMatch(violation -> violation.startsWith("common-domain must own a package"))
                .anyMatch(violation -> violation.startsWith("shared module of unknown kind"));
    }

    /** Spec 008, C8: the allowance for a package-only Rich layout is gone, for the migrated services and any other. */
    @Test
    void noRichServiceMayUseAPackageLayout() {
        for (String name : List.of("wallet", "ledger", "transactions", "cashier")) {
            assertThat(violations(service(name, RICH, "legacy-rich-allowed", single(name))))
                    .containsExactly(name + " has an unknown layout_state legacy-rich-allowed");
            assertThat(violations(service(name, RICH, Registry.NATIVE, single(name))))
                    .containsExactly(name + " is a materialized Rich service and must be modular");
        }
    }

    @Test
    void everyMaterializedRichServiceOfTheRepositoryIsModular() {
        assertThat(Registry.of(Path.of("..", "..")).materialized())
                .filteredOn(service -> RICH.equals(service.profile()))
                .extracting(Registry.Service::name, Registry.Service::modular)
                .containsExactlyInAnyOrder(
                        tuple("event-lifecycle", true),
                        tuple("market-catalog", true),
                        tuple("pricing-engine", true),
                        tuple("wallet", true),
                        tuple("ledger", true),
                        tuple("transactions", true));
    }

    /**
     * The profile of every service and deployable (ADR-018, ADR-020). A change of profile needs a superseding ADR, so it
     * is stated twice: a registry edit alone cannot move a Rich service out of the Rich rules, nor rename it away.
     */
    private static final Map<String, List<String>> PROFILES = Map.of(
            RICH,
            List.of(
                    "S04 compliance",
                    "S05 responsible-gaming",
                    "S07 event-lifecycle",
                    "S09 official-results",
                    "S10 market-catalog",
                    "S12 pricing-engine",
                    "S15 bet-product-rules",
                    "S17 wager-order",
                    "S19 exposure-risk",
                    "S21 promotions",
                    "S22 settlement",
                    "S23 cashout",
                    "S24 wallet",
                    "S25 transactions",
                    "S26 cashier",
                    "S28 ledger"),
            MODERATE,
            List.of(
                    "S01 tenancy-policy",
                    "S02 identity",
                    "S03 player-account",
                    "S06 sports-catalog",
                    "S13 trading-operations",
                    "S18 operational-limits",
                    "S20 player-trading-risk",
                    "S29 reconciliation",
                    "S31 integrity",
                    "S32 operations",
                    "recovery-control"),
            "functional-core-adapters",
            List.of(
                    "S08 sports-feed-adapter",
                    "S11 probability-model",
                    "S27 payment-adapter",
                    "S30 casino-adapter",
                    "S34 communications"),
            "simplified-cqrs-orchestration",
            List.of("S14 market-publication", "S16 bet-quote", "S33 reporting", "S35 experience-query"),
            "infrastructure-oriented",
            List.of("api-gateway", "websocket-gateway"));

    /** Every entry of the registry as its profile and its label: id and name, or the name of a deployable. */
    private static List<String> profileAssignments(String json) {
        JsonNode root = JsonMapper.builder().build().readTree(json);
        List<String> assignments = new ArrayList<>();
        for (String section : List.of("services", "technical_deployables")) {
            for (JsonNode node : root.path(section)) {
                String id = node.has("id") ? node.get("id").asString() + " " : "";
                assignments.add(node.get("profile").asString() + ": " + id
                        + node.get("name").asString());
            }
        }
        return assignments;
    }

    private static List<String> approvedAssignments() {
        return PROFILES.entrySet().stream()
                .flatMap(profile -> profile.getValue().stream().map(label -> profile.getKey() + ": " + label))
                .toList();
    }

    @Test
    void theProfileAssignmentsAreThoseOfAdr018AndAdr020() throws IOException {
        assertThat(profileAssignments(Files.readString(Path.of("..", "..", "docs/architecture/service-profiles.json"))))
                .containsExactlyInAnyOrderElementsOf(approvedAssignments());
    }

    @Test
    void aReclassifiedOrRelabelledServiceIsNoticed() {
        String json = """
                {"services": [{"id": "S24", "name": "wallet", "profile": "moderate-or-light-ddd-hexagonal"},
                              {"id": "S28", "name": "journal", "profile": "rich-ddd-hexagonal"}]}""";

        assertThat(profileAssignments(json))
                .containsExactly("moderate-or-light-ddd-hexagonal: S24 wallet", "rich-ddd-hexagonal: S28 journal")
                .noneMatch(approvedAssignments()::contains);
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
        return Registry.parse(
                registry(3, List.of(), service("cashier", RICH, Registry.MODULAR, modular("cashier", kinds))));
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
