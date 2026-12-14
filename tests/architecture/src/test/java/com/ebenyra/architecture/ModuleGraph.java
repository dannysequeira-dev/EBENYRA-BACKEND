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
    static final String PURE_PARENT = "ebenyra-pure-parent";

    private static final String HEADER = "The following files have been resolved:";

    private static final Set<String> COMMONS = Set.of("common-domain", "common-application", "common-recovery-trust");

    /** Registered internal edges of the infrastructure modules (spec 008, E3). */
    private static final Map<String, Set<String>> INFRASTRUCTURE_EDGES = Map.of(
            "infrastructure-platform", Set.of("common-domain", "common-application"),
            "infrastructure-dataaccess", Set.of("common-domain", "common-application"),
            "infrastructure-outbox", Set.of("common-domain", "common-application", "infrastructure-platform"),
            "infrastructure-recovery-admission",
                    Set.of("common-domain", "common-application", "common-recovery-trust", "infrastructure-platform"));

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
                        || INFRASTRUCTURE_EDGES.containsKey(to);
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

    private static boolean orm(Dependency dependency) {
        return dependency.groupId().startsWith("org.hibernate")
                || "jakarta.persistence".equals(dependency.groupId())
                || "spring-orm".equals(dependency.artifactId())
                || "spring-data-jpa".equals(dependency.artifactId());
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
                if (!SERVICE_PARENT.equals(pom.parentArtifactId())) {
                    violations.add(module.path() + " is an executable and must have the parent " + SERVICE_PARENT);
                }
            }
            if (PURE_KINDS.contains(module.kind()) && !PURE_PARENT.equals(pom.parentArtifactId())) {
                violations.add(module.path() + " is pure and must have the parent " + PURE_PARENT);
            }
        }
        for (Reactor.Pom pom : reactor.values()) {
            if (executable.contains(pom.path()) || "services/parent".equals(pom.path())) {
                continue;
            }
            if (pom.namesBootPlugin()) {
                violations.add(pom.path() + " names the Spring Boot plugin, which only executables use");
            }
            for (Reactor.Pom up = pom; up != null; up = byArtifact.get(up.parentArtifactId())) {
                if (SERVICE_PARENT.equals(up.parentArtifactId())) {
                    violations.add(pom.path() + " takes " + SERVICE_PARENT + " and is not an executable");
                    break;
                }
            }
        }
        return violations;
    }
}
