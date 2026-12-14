package com.ebenyra.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * The module graph test and the Enforcer guard are Maven plugins, which a POM can switch off or narrow. These checks
 * keep them as the root POM and {@code build/pure-parent} declare them. A property given on the command line is outside
 * what a POM check can see.
 */
final class BuildGuards {

    private static final String LIST = "maven-dependency-plugin";
    private static final String ENFORCER = "maven-enforcer-plugin";
    private static final String PURE = "build/pure-parent";

    /** What the pure parent bans, at least. */
    static final Set<String> BANNED = Set.of(
            "org.springframework*",
            "jakarta.*",
            "org.postgresql",
            "org.flywaydb",
            "tools.jackson*",
            "com.fasterxml*",
            "io.micrometer",
            "org.hibernate*",
            "org.apache.kafka");

    /** User properties of the two plugins: each can skip them or filter what they see. */
    private static final Pattern PROPERTY = Pattern.compile("(enforcer|mdep)\\..*|(include|exclude)(Scope|Types"
            + "|Classifiers|GroupIds|ArtifactIds)|excludeTransitive|outputFile|appendOutput");

    private BuildGuards() {}

    static List<String> violations(Path repository) {
        List<String> violations = new ArrayList<>();
        Stream.concat(Stream.of(""), Reactor.pomDirectories(repository).stream())
                .forEach(path ->
                        check(path, Reactor.project(repository.resolve(path).resolve("pom.xml")), violations));
        for (String config : List.of(".mvn/maven.config", ".mvn/jvm.config")) {
            Path file = repository.resolve(config);
            if (Files.exists(file) && read(file).matches("(?s).*-D(enforcer|mdep)\\..*")) {
                violations.add(config + " sets a property of a guard plugin");
            }
        }
        if (!Files.exists(repository.resolve(PURE).resolve("pom.xml"))) {
            violations.add(PURE + " is missing");
        }
        return violations;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void check(String path, Element project, List<String> violations) {
        String name = path.isEmpty() ? "the root POM" : path;
        for (Element properties : elements(project, "properties")) {
            for (Element property : elements(properties, "*")) {
                if (PROPERTY.matcher(property.getTagName()).matches()) {
                    violations.add(name + " sets the guard property " + property.getTagName());
                }
            }
        }
        if (path.isEmpty()
                && elements(project, "plugin").stream().noneMatch(plugin -> LIST.equals(text(plugin, "artifactId")))) {
            violations.add("the root POM no longer lists dependencies at process-test-classes");
        }
        boolean ruleFound = false;
        for (Element plugin : elements(project, "plugin")) {
            String artifact = text(plugin, "artifactId");
            if (LIST.equals(artifact)) {
                if (path.isEmpty()) {
                    checkList(plugin, violations);
                } else {
                    violations.add(name + " overrides " + LIST);
                }
            } else if (ENFORCER.equals(artifact)) {
                if (!path.isEmpty() && !PURE.equals(path)) {
                    violations.add(name + " overrides " + ENFORCER);
                }
                for (String off : List.of("skip", "fail", "failFast", "includes", "level")) {
                    if (!elements(plugin, off).isEmpty()) {
                        violations.add(name + " weakens " + ENFORCER + " with " + off);
                    }
                }
                ruleFound |= banned(plugin).containsAll(BANNED);
            }
        }
        if (PURE.equals(path) && !ruleFound) {
            violations.add(PURE + " does not ban " + BANNED);
        }
    }

    /** The excludes of a transitive bannedDependencies rule that an enforce execution runs. */
    private static List<String> banned(Element plugin) {
        return elements(plugin, "execution").stream()
                .filter(execution -> elements(execution, "goal").stream()
                        .anyMatch(goal -> "enforce".equals(goal.getTextContent().strip())))
                .flatMap(execution -> elements(execution, "bannedDependencies").stream())
                .filter(rule -> !"false".equals(text(rule, "searchTransitive")))
                .flatMap(rule -> elements(rule, "exclude").stream())
                .map(exclude -> exclude.getTextContent().strip())
                .toList();
    }

    private static void checkList(Element plugin, List<String> violations) {
        boolean listed = elements(plugin, "execution").stream()
                .anyMatch(execution -> "process-test-classes".equals(text(execution, "phase"))
                        && "list".equals(text(execution, "goal")));
        if (!listed) {
            violations.add("the root POM no longer lists dependencies at process-test-classes");
        }
        Set<String> expected = Set.of(
                "excludeTransitive=false",
                "outputFile=${project.build.directory}/dependencies.txt",
                "appendOutput=false");
        for (Element configuration : elements(plugin, "configuration")) {
            for (Element setting : elements(configuration, "*")) {
                String stated =
                        setting.getTagName() + "=" + setting.getTextContent().strip();
                if (!expected.contains(stated)) {
                    violations.add("the root POM narrows " + LIST + " with " + stated);
                }
            }
        }
    }

    private static List<Element> elements(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        List<Element> found = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            found.add((Element) nodes.item(i));
        }
        return found;
    }

    private static String text(Element parent, String tag) {
        return elements(parent, tag).stream()
                .findFirst()
                .map(element -> element.getTextContent().strip())
                .orElse(null);
    }
}
