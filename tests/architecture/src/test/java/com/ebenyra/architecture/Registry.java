package com.ebenyra.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The service registry, {@code docs/architecture/service-profiles.json}: which services and shared modules exist, their
 * profile (ADR-018, ADR-020), persistence (ADR-027) and layout (ADR-026). The gate reads it and hard-codes none of it.
 */
record Registry(int schemaVersion, List<Service> services, List<SharedModule> sharedModules) {

    static final int SCHEMA_VERSION = 3;

    static final String LEGACY = "legacy-rich-allowed";
    static final String NATIVE = "profile-native";
    static final String MODULAR = "modular";

    /**
     * The services that may still have the package-only Rich layout: those that had it when ADR-026 was accepted and are
     * not yet modular. A migration removes its service here. All three are modular now, so none may return to it.
     */
    static final Set<String> MAY_BE_LEGACY = Set.of();

    private static final String RICH = "rich-ddd-hexagonal";

    /** Module kinds of a modular Rich service, with the package below the service root that each one owns. */
    static final Map<String, String> MODULAR_KINDS = Map.of(
            "domain-core", ".domain.core",
            "domain-service", ".domain.service",
            "application", ".application",
            "dataaccess", ".dataaccess",
            "messaging", ".messaging",
            "integration", ".integration",
            "container", ".container");

    private static final Set<String> MANDATORY_KINDS = Set.of("domain-core", "domain-service", "container");

    static final Set<String> SHARED_KINDS = Set.of(
            "common-domain",
            "common-application",
            "common-recovery-trust",
            "infrastructure-platform",
            "infrastructure-dataaccess",
            "infrastructure-outbox",
            "infrastructure-recovery-admission");

    record Module(String path, String kind) {}

    record SharedModule(String path, String kind, String packageName) {}

    /** A service or technical deployable. {@code layoutState} is null and {@code modules} empty until it exists. */
    record Service(
            String name,
            String profile,
            String persistence,
            String stateAtAudit,
            String layoutState,
            List<Module> modules) {

        boolean materialized() {
            return layoutState != null || !modules.isEmpty();
        }

        boolean modular() {
            return MODULAR.equals(layoutState);
        }

        boolean ormFirst() {
            return persistence != null && persistence.startsWith("orm-first");
        }

        String rootPackage() {
            return "com.ebenyra." + name.replace("-", "");
        }

        Set<String> moduleKinds() {
            return Set.copyOf(modules.stream().map(Module::kind).toList());
        }
    }

    /** A module that must be in the reactor, with the package it owns. {@code service} is null for a shared one. */
    record RegisteredModule(String path, String kind, Service service, String packageName) {}

    static Registry of(Path repository) {
        try {
            return parse(Files.readString(
                    repository.resolve("docs/architecture/service-profiles.json"), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Registry parse(String json) {
        JsonNode root = JsonMapper.builder().build().readTree(json);
        List<Service> services = new ArrayList<>();
        for (String section : List.of("services", "technical_deployables")) {
            for (JsonNode node : root.path(section)) {
                List<Module> modules = new ArrayList<>();
                for (JsonNode module : node.path("modules")) {
                    modules.add(new Module(text(module, "path"), text(module, "kind")));
                }
                services.add(new Service(
                        text(node, "name"),
                        text(node, "profile"),
                        text(node, "persistence"),
                        text(node, "state_at_audit"),
                        text(node, "layout_state"),
                        List.copyOf(modules)));
            }
        }
        List<SharedModule> shared = new ArrayList<>();
        for (JsonNode node : root.path("shared_modules")) {
            shared.add(new SharedModule(text(node, "path"), text(node, "kind"), text(node, "package")));
        }
        return new Registry(root.path("schema_version").asInt(), List.copyOf(services), List.copyOf(shared));
    }

    private static String text(JsonNode node, String field) {
        return node.has(field) ? node.get(field).asString() : null;
    }

    List<Service> materialized() {
        return services.stream().filter(Service::materialized).toList();
    }

    List<RegisteredModule> modules() {
        Stream<RegisteredModule> shared = sharedModules.stream()
                .map(module -> new RegisteredModule(module.path(), module.kind(), null, module.packageName()));
        Stream<RegisteredModule> owned = materialized().stream()
                .flatMap(service -> service.modules().stream()
                        .map(module -> new RegisteredModule(
                                module.path(),
                                module.kind(),
                                service,
                                service.rootPackage() + MODULAR_KINDS.getOrDefault(module.kind(), ""))));
        return Stream.concat(shared, owned).toList();
    }

    /** What makes the registry inconsistent in itself. Empty when it is sound. */
    List<String> violations() {
        return violations(MAY_BE_LEGACY);
    }

    /** The same checks with the services that may be legacy named by a fixture. */
    List<String> violations(Set<String> mayBeLegacy) {
        List<String> violations = new ArrayList<>();
        if (schemaVersion != SCHEMA_VERSION) {
            violations.add("schema_version is " + schemaVersion + ", the gate reads " + SCHEMA_VERSION);
        }
        Set<String> names = new HashSet<>();
        services.stream()
                .filter(service -> !names.add(service.name()))
                .forEach(service -> violations.add("service listed twice: " + service.name()));
        Set<String> paths = new HashSet<>();
        modules().stream()
                .filter(module -> !paths.add(module.path()))
                .forEach(module -> violations.add("module path listed twice: " + module.path()));
        services.forEach(service -> check(service, mayBeLegacy, violations));
        Set<String> kinds = new HashSet<>();
        sharedModules.forEach(module -> check(module, kinds, violations));
        return violations;
    }

    private static void check(Service service, Set<String> mayBeLegacy, List<String> violations) {
        if (!service.materialized()) {
            return;
        }
        String name = service.name();
        if (service.layoutState() == null || service.modules().isEmpty()) {
            violations.add(name + " states only one of layout_state and modules");
            return;
        }
        boolean rich = RICH.equals(service.profile());
        if (service.modular() && mayBeLegacy.contains(name)) {
            violations.add(name + " is modular: remove it from MAY_BE_LEGACY, which only shrinks");
        }
        switch (service.layoutState()) {
            case LEGACY -> {
                if (!mayBeLegacy.contains(name)) {
                    violations.add(name + " is not one of the audited services that may keep the legacy Rich layout");
                }
                if ("not-materialized".equals(service.stateAtAudit())) {
                    violations.add(name + " did not exist at the audit and can never be legacy");
                }
                if (!rich) {
                    violations.add(name + " is not a Rich service and cannot be legacy Rich");
                }
                checkSingle(service, violations);
            }
            case NATIVE -> {
                if (rich) {
                    violations.add(name + " is a Rich service: it is either " + LEGACY + " or " + MODULAR);
                }
                checkSingle(service, violations);
            }
            case MODULAR -> {
                if (!rich) {
                    violations.add(name + " is not a Rich service and takes no Rich modules");
                }
                checkModular(service, violations);
            }
            default -> violations.add(name + " has an unknown layout_state " + service.layoutState());
        }
    }

    private static void checkSingle(Service service, List<String> violations) {
        List<Module> expected = List.of(new Module("services/" + service.name(), "service"));
        if (!service.modules().equals(expected)) {
            violations.add(
                    service.name() + " must be exactly one module of kind service at services/" + service.name());
        }
    }

    private static void checkModular(Service service, List<String> violations) {
        String name = service.name();
        Set<String> seen = new HashSet<>();
        for (Module module : service.modules()) {
            if (module.kind() == null || !MODULAR_KINDS.containsKey(module.kind())) {
                violations.add(name + " has a module of unknown kind " + module.kind());
            } else if (!seen.add(module.kind())) {
                violations.add(name + " has two modules of kind " + module.kind());
            }
            if (module.path() == null || !module.path().startsWith("services/" + name + "/")) {
                violations.add(name + " has a module outside services/" + name + ": " + module.path());
            }
        }
        MANDATORY_KINDS.stream()
                .filter(kind -> !seen.contains(kind))
                .sorted()
                .forEach(kind -> violations.add(name + " has no " + kind + " module"));
    }

    private static void check(SharedModule module, Set<String> kinds, List<String> violations) {
        if (module.kind() == null || !SHARED_KINDS.contains(module.kind())) {
            violations.add("shared module of unknown kind: " + module.path() + " " + module.kind());
            return;
        }
        if (!kinds.add(module.kind())) {
            violations.add("two shared modules of kind " + module.kind());
        }
        String group = module.kind().startsWith("common-") ? "common" : "infrastructure";
        if (module.path() == null || !module.path().startsWith(group + "/")) {
            violations.add(module.kind() + " must live below " + group + "/: " + module.path());
        }
        if (module.packageName() == null || !module.packageName().startsWith("com.ebenyra." + group + ".")) {
            violations.add(module.kind() + " must own a package below com.ebenyra." + group);
        }
    }
}
