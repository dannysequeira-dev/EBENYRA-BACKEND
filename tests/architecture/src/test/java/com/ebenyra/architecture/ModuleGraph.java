package com.ebenyra.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The dependency matrix of ADR-026 and spec 008, judged on the resolved transitive dependencies of each module as
 * {@code maven-dependency-plugin:list} writes them.
 */
final class ModuleGraph {

    static final String GROUP = "com.ebenyra";
    static final String SERVICE_PARENT = "ebenyra-service-parent";
    /** For executables that the registry makes stateless: it brings no database. */
    static final String STATELESS_PARENT = "ebenyra-stateless-service-parent";

    private static final Set<String> PARENT_DIRECTORIES = Set.of("services/parent", "services/stateless-parent");
    static final String PURE_PARENT = "ebenyra-pure-parent";

    private static final String HEADER = "The following files have been resolved:";

    private static final Set<String> COMMONS = Set.of("common-domain", "common-application", "common-recovery-trust");

    /** Registered internal edges of the infrastructure modules (spec 008, E3). */
    private static final Map<String, Set<String>> INFRASTRUCTURE_EDGES = Map.of(
            "infrastructure-platform", Set.of("common-domain", "common-application"),
            "infrastructure-dataaccess", Set.of("common-domain", "common-application"),
            "infrastructure-outbox", Set.of("common-domain", "common-application", "infrastructure-platform"),
            "infrastructure-messaging",
                    Set.of("common-domain", "common-application", "infrastructure-platform", "infrastructure-outbox"),
            "infrastructure-recovery-admission",
                    Set.of("common-domain", "common-application", "common-recovery-trust", "infrastructure-platform"),
            "infrastructure-delegated-context",
                    Set.of("common-domain", "common-application", "infrastructure-platform"),
            "infrastructure-edge-authentication",
                    Set.of("common-domain", "common-application", "infrastructure-platform"));

    /**
     * The dependencies that a parent POM of the reactor may declare for everything below it, by artifactId. A parent that
     * is not listed declares none. Only the service parent is listed: the executables share the web server, the
     * database they own and migrate, and the health, metric and trace endpoints that their healthcheck and the
     * observability stack read. No com.ebenyra module is ever inherited: an executable declares the modules its own
     * wiring uses.
     */
    static final Map<String, Set<String>> INHERITED_DEPENDENCIES = Map.of(
            SERVICE_PARENT,
            Set.of(
                    "org.springframework.boot:spring-boot-starter-webmvc",
                    "org.springframework.boot:spring-boot-starter-jdbc",
                    "org.springframework.boot:spring-boot-starter-flyway",
                    "org.flywaydb:flyway-database-postgresql",
                    "org.postgresql:postgresql",
                    "org.springframework.boot:spring-boot-starter-actuator",
                    "org.springframework.boot:spring-boot-starter-opentelemetry",
                    "io.micrometer:micrometer-registry-prometheus"),
            STATELESS_PARENT,
            Set.of(
                    "org.springframework.boot:spring-boot-starter-webmvc",
                    "org.springframework.boot:spring-boot-starter-actuator",
                    "org.springframework.boot:spring-boot-starter-opentelemetry",
                    "io.micrometer:micrometer-registry-prometheus"));

    private static final String PLATFORM = "ebenyra-infrastructure-platform";
    private static final String DATAACCESS = "ebenyra-infrastructure-dataaccess";
    private static final String OUTBOX = "ebenyra-infrastructure-outbox";
    private static final String MESSAGING = "ebenyra-infrastructure-messaging";
    private static final String ADMISSION = "ebenyra-infrastructure-recovery-admission";
    private static final String DELEGATED_CONTEXT = "ebenyra-infrastructure-delegated-context";
    /** The door of people: the API gateway alone (Spec 012, D012-5). */
    private static final String EDGE_AUTHENTICATION = "ebenyra-infrastructure-edge-authentication";

    /** The services of money and recovery: they take no delegated context (ADR-030). */
    private static final Set<String> FINANCIAL =
            Set.of("wallet", "ledger", "transactions", "reconciliation", "recovery-control");

    /**
     * The infrastructure modules that an executable declares in its own POM, by service, each justified by what the
     * service wires. The financial services take all four: the web platform, the transaction boundary, the outbox of the
     * events they publish and the recovery admission fence. Reconciliation writes its own run tables under the
     * transaction boundary, publishes events and is fenced. The recovery control plane serves the platform and keeps its
     * records under the transaction boundary, but has no outbox table and does not wire the fence (it issues the
     * leases), so it takes neither. A service that is not listed may declare none, which forces its first
     * infrastructure dependency to be justified here.
     */
    static final Map<String, Set<String>> EXECUTABLE_INFRASTRUCTURE = Map.ofEntries(
            Map.entry("wallet", Set.of(PLATFORM, DATAACCESS, OUTBOX, ADMISSION)),
            Map.entry("ledger", Set.of(PLATFORM, DATAACCESS, OUTBOX, ADMISSION)),
            Map.entry("transactions", Set.of(PLATFORM, DATAACCESS, OUTBOX, ADMISSION)),
            Map.entry("reconciliation", Set.of(PLATFORM, DATAACCESS, OUTBOX, ADMISSION)),
            Map.entry("recovery-control", Set.of(PLATFORM, DATAACCESS)),
            Map.entry("tenancy-policy", Set.of(PLATFORM, DATAACCESS, DELEGATED_CONTEXT)),
            Map.entry("identity", Set.of(PLATFORM, DATAACCESS, DELEGATED_CONTEXT)),
            Map.entry("player-account", Set.of(PLATFORM, DATAACCESS, DELEGATED_CONTEXT)),
            Map.entry("sports-catalog", Set.of(PLATFORM, DATAACCESS)),
            Map.entry("event-lifecycle", Set.of(PLATFORM, DATAACCESS, MESSAGING)),
            Map.entry("market-catalog", Set.of(PLATFORM, DATAACCESS, MESSAGING)),
            Map.entry("probability-model", Set.of(PLATFORM, DATAACCESS, OUTBOX)),
            Map.entry("pricing-engine", Set.of(PLATFORM, DATAACCESS, OUTBOX, MESSAGING)),
            Map.entry("sports-feed-adapter", Set.of(PLATFORM, DATAACCESS, OUTBOX)),
            Map.entry("trading-operations", Set.of(PLATFORM, DATAACCESS, OUTBOX, DELEGATED_CONTEXT)),
            Map.entry("market-publication", Set.of(PLATFORM, DATAACCESS, OUTBOX, MESSAGING, DELEGATED_CONTEXT)),
            Map.entry("experience-query", Set.of(PLATFORM, DATAACCESS, OUTBOX, MESSAGING, DELEGATED_CONTEXT)),
            Map.entry("api-gateway", Set.of(PLATFORM, DELEGATED_CONTEXT, EDGE_AUTHENTICATION)),
            Map.entry("websocket-gateway", Set.of(PLATFORM)));

    /** The kinds that are libraries of an executable: a starter belongs to the executable that wires it. */
    private static final Set<String> STARTER_FREE_KINDS =
            Set.of("domain-core", "domain-service", "application", "dataaccess", "messaging", "integration");

    private static final Set<String> PURE_KINDS =
            Set.of("common-domain", "common-application", "common-recovery-trust", "domain-core", "domain-service");

    record Dependency(String groupId, String artifactId, String type, String classifier, String scope) {

        boolean production() {
            return !"test".equals(scope);
        }

        @Override
        public String toString() {
            return groupId + ":" + artifactId + ":" + type + (classifier.isEmpty() ? "" : ":" + classifier) + ":"
                    + scope;
        }
    }

    private ModuleGraph() {}

    /** One line of the list: {@code group:artifact:type[:classifier]:version:scope[ more]}. */
    static Dependency dependency(String line) {
        String[] parts = line.strip().split(" ", 2)[0].split(":");
        if (parts.length == 5) {
            return new Dependency(parts[0], parts[1], parts[2], "", parts[4]);
        }
        if (parts.length == 6) {
            return new Dependency(parts[0], parts[1], parts[2], parts[3], parts[5]);
        }
        throw new IllegalArgumentException("Not a dependency line: " + line);
    }

    /** Fails on anything unexpected, so that a change of the format cannot empty the check. */
    static List<Dependency> parse(List<String> lines) {
        List<String> content = lines.stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
        if (content.isEmpty() || !HEADER.equals(content.getFirst())) {
            throw new IllegalArgumentException("Not a dependency list: " + content);
        }
        return content.stream()
                .skip(1)
                .filter(line -> !"none".equals(line))
                .map(ModuleGraph::dependency)
                .toList();
    }

    static List<Dependency> read(Path file) {
        try {
            return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "No dependency list " + file + "; run the build through its " + "process-test-classes phase", e);
        }
    }

    /**
     * The violations of one module.
     *
     * @param internal every registered module by its artifactId
     */
    static List<String> violations(
            Registry.RegisteredModule module,
            List<Dependency> dependencies,
            Map<String, Registry.RegisteredModule> internal) {
        List<String> violations = new ArrayList<>();
        String kind = module.kind();
        Registry.Service service = module.service();
        for (Dependency dependency : dependencies) {
            if (dependency.production()
                    && ("test-jar".equals(dependency.type()) || "tests".equals(dependency.classifier()))) {
                violations.add(module.path() + " takes a test artifact outside test scope: " + dependency);
            }
            if (GROUP.equals(dependency.groupId())) {
                Registry.RegisteredModule target = internal.get(dependency.artifactId());
                if (target != null
                        && target.service() != null
                        && !target.service().equals(service)) {
                    violations.add(module.path() + " depends on another service: " + dependency);
                } else if (dependency.production() && !allowedInternal(module, target)) {
                    violations.add(module.path() + " may not depend on " + dependency);
                }
            } else if (dependency.production() && !allowedExternal(kind, dependency)) {
                violations.add(module.path() + " may not use " + dependency);
            }
            if (dependency.production() && stateless(service) && persists(dependency)) {
                violations.add(module.path() + " is stateless and may not use " + dependency);
            }
            if (dependency.production()
                    && service != null
                    && door(internal.get(dependency.artifactId()))
                    && !"api-gateway".equals(service.name())) {
                violations.add(module.path() + " is not the gateway and may not take " + dependency);
            }
            if (dependency.production() && financial(service) && verifier(internal.get(dependency.artifactId()))) {
                violations.add(module.path() + " is financial and may not take " + dependency);
            }
            if (dependency.production()
                    && securityLibrary(dependency)
                    && !identity(service)
                    && !joseOfTheVerifier(kind, dependencies, dependency)) {
                violations.add(module.path() + " takes an authentication library of S02 (ADR-029): " + dependency);
            }
            if (dependency.production() && filterChainLibrary(dependency)) {
                violations.add(
                        module.path() + " would install a second security filter chain (ADR-029): " + dependency);
            }
            if (dependency.production() && orm(dependency) && !ormAllowed(service, kind)) {
                violations.add(module.path() + " takes ORM against the persistence registry (ADR-027): " + dependency);
            }
        }
        return violations;
    }

    private static boolean allowedInternal(Registry.RegisteredModule module, Registry.RegisteredModule target) {
        if (target == null) {
            return false;
        }
        String kind = module.kind();
        String to = target.kind();
        if (INFRASTRUCTURE_EDGES.containsKey(kind)) {
            return INFRASTRUCTURE_EDGES.get(kind).contains(to);
        }
        return switch (kind) {
            case "common-domain" -> false;
            case "common-application", "common-recovery-trust" -> "common-domain".equals(to);
            case "domain-core" -> "common-domain".equals(to);
            case "domain-service" ->
                "domain-core".equals(to)
                        || "common-domain".equals(to)
                        || "common-application".equals(to)
                        // Spec 008, E1: Transactions only.
                        || ("common-recovery-trust".equals(to)
                                && "transactions".equals(module.service().name()));
            case "application", "dataaccess", "messaging", "integration" ->
                "domain-core".equals(to)
                        || "domain-service".equals(to)
                        || COMMONS.contains(to)
                        || INFRASTRUCTURE_EDGES.containsKey(to)
                                // Only the messaging of a service reaches the broker transport.
                                && (!"infrastructure-messaging".equals(to) || "messaging".equals(kind));
            // Another service was refused above: what remains is its own modules and the shared ones.
            case "container", "service" -> true;
            default -> false;
        };
    }

    private static boolean allowedExternal(String kind, Dependency dependency) {
        String group = dependency.groupId();
        return switch (kind) {
            case "common-domain", "common-application", "common-recovery-trust", "domain-core" -> false;
            case "domain-service" -> "org.slf4j".equals(group) && "slf4j-api".equals(dependency.artifactId());
            case "application" ->
                !group.startsWith("org.postgresql")
                        && !group.startsWith("org.flywaydb")
                        && !group.startsWith("org.hibernate");
            default -> true;
        };
    }

    private static boolean stateless(Registry.Service service) {
        return service != null && "none-stateless".equals(service.persistence());
    }

    /** What a database is reached or migrated with. */
    private static boolean persists(Dependency dependency) {
        return dependency.groupId().startsWith("org.postgresql")
                || dependency.groupId().startsWith("org.flywaydb")
                || "spring-jdbc".equals(dependency.artifactId())
                || "ebenyra-infrastructure-dataaccess".equals(dependency.artifactId())
                || "ebenyra-infrastructure-outbox".equals(dependency.artifactId());
    }

    private static boolean orm(Dependency dependency) {
        return dependency.groupId().startsWith("org.hibernate")
                || "jakarta.persistence".equals(dependency.groupId())
                || "spring-orm".equals(dependency.artifactId())
                || "spring-data-jpa".equals(dependency.artifactId());
    }

    /** The libraries that only S02 takes. JOSE verification moves to its own module with the delegated context. */
    private static boolean securityLibrary(Dependency dependency) {
        return dependency.groupId().startsWith("org.springframework.security")
                || dependency.groupId().startsWith("org.bouncycastle")
                || dependency.groupId().startsWith("com.nimbusds")
                || dependency.groupId().startsWith("com.webauthn4j");
    }

    private static boolean door(Registry.RegisteredModule target) {
        return target != null && "infrastructure-edge-authentication".equals(target.kind());
    }

    private static boolean identity(Registry.Service service) {
        return service != null && "identity".equals(service.name());
    }

    private static boolean verifier(Registry.RegisteredModule target) {
        return target != null && "infrastructure-delegated-context".equals(target.kind());
    }

    private static boolean financial(Registry.Service service) {
        return service != null && FINANCIAL.contains(service.name());
    }

    /**
     * The JOSE library in the verifier module, and in a module that gets it through that module. A declaration of its
     * own is refused by {@link #declarationViolations}.
     */
    private static boolean joseOfTheVerifier(String kind, List<Dependency> all, Dependency dependency) {
        return "nimbus-jose-jwt".equals(dependency.artifactId())
                && ("infrastructure-delegated-context".equals(kind)
                        || all.stream()
                                .anyMatch(other -> other.production() && DELEGATED_CONTEXT.equals(other.artifactId())));
    }

    /** No module may take these: ServiceAuthFilter stays the only entry. */
    private static boolean filterChainLibrary(Dependency dependency) {
        return "spring-security-config".equals(dependency.artifactId())
                || (dependency.artifactId().startsWith("spring-boot")
                        && dependency.artifactId().contains("security"));
    }

    /** ORM only in the persistence adapter and the wiring of a service that the registry makes ORM-first. */
    private static boolean ormAllowed(Registry.Service service, String kind) {
        return service != null
                && service.ormFirst()
                && Set.of("dataaccess", "container", "service").contains(kind);
    }

    /**
     * Only a container and a single-module service are executables: only they take the service parent, which carries the
     * Spring Boot repackage execution. Pure modules take the pure parent, which carries the Enforcer guard.
     */
    static List<String> parentViolations(Map<String, Reactor.Pom> reactor, List<Registry.RegisteredModule> modules) {
        Map<String, Reactor.Pom> byArtifact = new java.util.HashMap<>();
        reactor.values().forEach(pom -> byArtifact.put(pom.artifactId(), pom));
        Set<String> executable = new java.util.HashSet<>();
        List<String> violations = new ArrayList<>();
        for (Registry.RegisteredModule module : modules) {
            Reactor.Pom pom = reactor.get(module.path());
            if (pom == null) {
                violations.add(module.path() + " is not in the reactor");
                continue;
            }
            if ("container".equals(module.kind()) || "service".equals(module.kind())) {
                executable.add(module.path());
                String wanted = stateless(module.service()) ? STATELESS_PARENT : SERVICE_PARENT;
                if (!wanted.equals(pom.parentArtifactId())) {
                    violations.add(module.path() + " is an executable and must have the parent " + wanted);
                }
            }
            if (PURE_KINDS.contains(module.kind()) && !PURE_PARENT.equals(pom.parentArtifactId())) {
                violations.add(module.path() + " is pure and must have the parent " + PURE_PARENT);
            }
        }
        for (Reactor.Pom pom : reactor.values()) {
            if (executable.contains(pom.path()) || PARENT_DIRECTORIES.contains(pom.path())) {
                continue;
            }
            if (pom.namesBootPlugin()) {
                violations.add(pom.path() + " names the Spring Boot plugin, which only executables use");
            }
            for (Reactor.Pom up = pom; up != null; up = byArtifact.get(up.parentArtifactId())) {
                if (SERVICE_PARENT.equals(up.parentArtifactId()) || STATELESS_PARENT.equals(up.parentArtifactId())) {
                    violations.add(pom.path() + " takes " + up.parentArtifactId() + " and is not an executable");
                    break;
                }
            }
        }
        return violations;
    }

    /**
     * Dependencies that a module takes from a parent POM that is not on the justified list. Every POM of the reactor is
     * judged, the parents included, so that a dependency cannot be added to a generic parent for the modules below it
     * to inherit by accident.
     */
    static List<String> inheritedViolations(Map<String, Reactor.Pom> reactor) {
        Map<String, Reactor.Pom> byArtifact = new java.util.HashMap<>();
        reactor.values().forEach(pom -> byArtifact.put(pom.artifactId(), pom));
        List<String> violations = new ArrayList<>();
        for (Reactor.Pom pom : reactor.values()) {
            Set<Reactor.Pom> seen = new java.util.HashSet<>();
            for (Reactor.Pom up = byArtifact.get(pom.parentArtifactId());
                    up != null && seen.add(up);
                    up = byArtifact.get(up.parentArtifactId())) {
                Set<String> justified = INHERITED_DEPENDENCIES.getOrDefault(up.artifactId(), Set.of());
                for (Reactor.Declared declared : up.dependencies()) {
                    if (!justified.contains(declared.coordinates())) {
                        violations.add(pom.path() + " inherits " + declared.coordinates() + " from " + up.artifactId()
                                + ", which is not on the justified list of inherited dependencies");
                    }
                }
            }
        }
        return violations;
    }

    /**
     * A dependency is named by literal coordinates. A property in the group or the artifact would let the matrix and the
     * justified lists be judged on a name that is not the one that resolves, so every POM of the reactor, the parents
     * and the profiles included, refuses it.
     */
    static List<String> coordinateViolations(Map<String, Reactor.Pom> reactor) {
        List<String> violations = new ArrayList<>();
        for (Reactor.Pom pom : reactor.values()) {
            for (Reactor.Declared declared : pom.dependencies()) {
                if (declared.groupId() == null
                        || declared.artifactId() == null
                        || declared.groupId().contains("${")
                        || declared.artifactId().contains("${")) {
                    violations.add(pom.path() + " declares a dependency whose coordinates are missing or computed: "
                            + declared.coordinates());
                }
            }
        }
        return violations;
    }

    /**
     * What an executable declares in its own POM must be justified for its service, and the libraries of an executable
     * declare no Spring Boot starter.
     */
    static List<String> declarationViolations(
            Map<String, Reactor.Pom> reactor, List<Registry.RegisteredModule> modules) {
        List<String> violations = new ArrayList<>();
        for (Registry.RegisteredModule module : modules) {
            Reactor.Pom pom = reactor.get(module.path());
            if (pom == null) {
                violations.add(module.path() + " is not in the reactor");
                continue;
            }
            boolean executable = "container".equals(module.kind()) || "service".equals(module.kind());
            for (Reactor.Declared declared : pom.dependencies()) {
                if (declared.production()
                        && "com.nimbusds".equals(declared.groupId())
                        && !identity(module.service())
                        && !"infrastructure-delegated-context".equals(module.kind())) {
                    violations.add(module.path() + " declares " + declared.artifactId()
                            + ", which only S02 and the verifier module declare (ADR-029)");
                }
                boolean infrastructure = GROUP.equals(declared.groupId())
                        && declared.artifactId().startsWith("ebenyra-infrastructure-");
                if (executable
                        && infrastructure
                        && declared.production()
                        && !EXECUTABLE_INFRASTRUCTURE
                                .getOrDefault(module.service().name(), Set.of())
                                .contains(declared.artifactId())) {
                    violations.add(module.path() + " declares " + declared.artifactId()
                            + ", which its service does not wire (see EXECUTABLE_INFRASTRUCTURE)");
                }
                if (STARTER_FREE_KINDS.contains(module.kind())
                        && declared.production()
                        && "org.springframework.boot".equals(declared.groupId())
                        && declared.artifactId().startsWith("spring-boot-starter")) {
                    violations.add(module.path() + " is a library of an executable and declares the starter "
                            + declared.artifactId()
                            + ": declare the Spring module it uses, and leave the starter to the executable");
                }
            }
        }
        return violations;
    }
}
