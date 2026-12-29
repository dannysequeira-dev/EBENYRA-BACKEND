package com.ebenyra.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * The Maven reactor as the POMs declare it, followed recursively from the root, and the checks that the registry, the
 * reactor and the files on disk describe the same modules.
 */
final class Reactor {

    private static final Set<String> SKIPPED = Set.of("target", ".git", "graphify-out", "node_modules");

    /** A dependency as one POM declares it itself, not as it resolves. {@code scope} is {@code compile} by default. */
    record Declared(String groupId, String artifactId, String scope) {

        String coordinates() {
            return groupId + ":" + artifactId;
        }

        boolean production() {
            return !"test".equals(scope);
        }
    }

    /**
     * A module of the reactor. {@code path} is relative to the repository; the root is the empty string.
     *
     * @param dependencies the entries of the {@code dependencies} element of this POM and of its profiles only, not of
     *     its parents and not the managed ones
     */
    record Pom(
            String path,
            String artifactId,
            String packaging,
            String parentArtifactId,
            List<String> modules,
            boolean namesBootPlugin,
            List<Declared> dependencies) {

        boolean aggregator() {
            return "pom".equals(packaging) && !modules.isEmpty();
        }
    }

    private Reactor() {}

    /** Every module of the reactor by path, the root included. */
    static Map<String, Pom> read(Path repository) {
        Map<String, Pom> modules = new LinkedHashMap<>();
        read(repository, "", modules);
        return modules;
    }

    private static void read(Path repository, String path, Map<String, Pom> into) {
        Pom pom = parse(repository.resolve(path).resolve("pom.xml"), path);
        if (into.put(path, pom) != null) {
            return;
        }
        for (String module : pom.modules()) {
            String child = Path.of(path).resolve(module).normalize().toString().replace('\\', '/');
            read(repository, child, into);
        }
    }

    /** The root element of a POM. */
    static Element project(Path file) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            return factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Unreadable POM " + file, e);
        }
    }

    private static Pom parse(Path file, String path) {
        Element project = project(file);
        List<String> modules = children(project, "modules").stream()
                .flatMap(list -> children(list, "module").stream())
                .map(module -> module.getTextContent().strip())
                .toList();
        boolean bootPlugin = false;
        NodeList plugins = project.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            bootPlugin |= "spring-boot-maven-plugin".equals(text((Element) plugins.item(i), "artifactId"));
        }
        String packaging = text(project, "packaging");
        return new Pom(
                path,
                text(project, "artifactId"),
                packaging == null ? "jar" : packaging,
                children(project, "parent").stream()
                        .findFirst()
                        .map(parent -> text(parent, "artifactId"))
                        .orElse(null),
                modules,
                bootPlugin,
                declared(project));
    }

    /** The dependencies that the POM at this path declares, in its profiles as well as directly. */
    static List<Declared> declaredIn(Path file) {
        return declared(project(file));
    }

    /**
     * What a POM declares itself: the {@code dependencies} of the project and of every profile, so that a dependency
     * cannot be hidden in a profile that a build activates. Both are judged alike.
     */
    private static List<Declared> declared(Element project) {
        List<Element> lists = new ArrayList<>(children(project, "dependencies"));
        children(project, "profiles").stream()
                .flatMap(profiles -> children(profiles, "profile").stream())
                .forEach(profile -> lists.addAll(children(profile, "dependencies")));
        return lists.stream()
                .flatMap(list -> children(list, "dependency").stream())
                .map(dependency -> {
                    String scope = text(dependency, "scope");
                    return new Declared(
                            text(dependency, "groupId"),
                            text(dependency, "artifactId"),
                            scope == null ? "compile" : scope);
                })
                .toList();
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name)) {
                found.add(element);
            }
        }
        return found;
    }

    private static String text(Element parent, String name) {
        return children(parent, name).stream()
                .findFirst()
                .map(element -> element.getTextContent().strip())
                .orElse(null);
    }

    /** Every directory below the repository that holds a {@code pom.xml}, the root excluded. */
    static List<String> pomDirectories(Path repository) {
        List<String> found = new ArrayList<>();
        try {
            Files.walkFileTree(repository, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    return !directory.equals(repository) && SKIPPED.contains(String.valueOf(directory.getFileName()))
                            ? FileVisitResult.SKIP_SUBTREE
                            : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if ("pom.xml".equals(String.valueOf(file.getFileName())) && !repository.equals(file.getParent())) {
                        found.add(repository
                                .relativize(file.getParent())
                                .toString()
                                .replace('\\', '/'));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found.stream().sorted().toList();
    }

    /** Where the registry, the reactor and the files on disk disagree. Empty when they describe the same modules. */
    static List<String> violations(Path repository, Registry registry) {
        Map<String, Pom> reactor = read(repository);
        Set<String> registered =
                registry.modules().stream().map(Registry.RegisteredModule::path).collect(Collectors.toSet());
        List<String> violations = new ArrayList<>();
        pomDirectories(repository).stream()
                .filter(path -> !reactor.containsKey(path))
                .forEach(path -> violations.add("POM outside the reactor: " + path));
        registered.stream()
                .filter(path -> !reactor.containsKey(path))
                .sorted()
                .forEach(path -> violations.add("registered module is not in the reactor: " + path));
        reactor.values().stream()
                .filter(pom -> !pom.path().isEmpty() && !registered.contains(pom.path()))
                .forEach(pom -> {
                    boolean exempt = pom.path().startsWith("tests/")
                            || pom.path().startsWith("build/")
                            || "services/parent".equals(pom.path())
                            || "services/stateless-parent".equals(pom.path())
                            || pom.aggregator();
                    if (!exempt) {
                        violations.add("unregistered module in the reactor: " + pom.path());
                    } else if (!pom.path().startsWith("tests/")
                            && Files.isDirectory(repository.resolve(pom.path()).resolve("src/main/java"))) {
                        violations.add("a parent or aggregator holds production sources: " + pom.path());
                    }
                });
        // tests/ modules may be unregistered, so they may not hold production code.
        reactor.keySet().stream()
                .filter(path -> path.startsWith("tests/") && !registered.contains(path))
                .filter(path -> Files.isDirectory(repository.resolve(path).resolve("src/main/java")))
                .forEach(path -> violations.add("a test module holds production sources: " + path));
        return violations;
    }
}
