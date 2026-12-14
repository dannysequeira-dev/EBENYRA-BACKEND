package com.ebenyra.architecture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Checks that compiled classes cannot show: empty directories leave no bytecode behind. */
final class SourceTree {

    private SourceTree() {}

    /** Directories under a Java source root that hold no type: empty, or only package metadata. */
    static List<Path> emptyPackages(Path sourceRoot) {
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            return paths.filter(Files::isDirectory)
                    .filter(SourceTree::isEmptyLeaf)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean isEmptyLeaf(Path directory) {
        try (Stream<Path> children = Files.list(directory)) {
            return children.allMatch(child -> child.getFileName().toString().equals("package-info.java"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The package names of the service directories that contain production Java code. A package name
     * cannot hold the hyphen that a directory name may.
     */
    static List<String> servicesWithCode(Path repository) {
        try (Stream<Path> services = Files.list(repository.resolve("services"))) {
            return services.filter(service -> Files.isDirectory(service.resolve("src/main/java")))
                    .map(service -> service.getFileName().toString().replace("-", ""))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Path> mainSourceRoots(Path repository) {
        Stream<String> services =
                modules(repository.resolve("services")).stream().map(name -> "services/" + name);
        return Stream.concat(sharedModules(repository).stream(), services)
                .map(module -> repository.resolve(module).resolve("src/main/java"))
                .filter(Files::isDirectory)
                .toList();
    }

    /** Every module at any depth below common and infrastructure, as a repository path with forward slashes. */
    static List<String> sharedModules(Path repository) {
        return Stream.of("common", "infrastructure")
                .flatMap(group -> {
                    try (Stream<Path> files = Files.walk(repository.resolve(group))) {
                        return files
                                .filter(file -> file.getFileName().toString().equals("pom.xml"))
                                .map(file -> repository
                                        .relativize(file.getParent())
                                        .toString()
                                        .replace('\\', '/'))
                                .toList()
                                .stream();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .sorted()
                .toList();
    }

    /** Java sources of a source root that do not live below the given package directory. */
    static List<Path> sourcesOutside(Path sourceRoot, Path packageDirectory) {
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            return files.filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> !file.startsWith(sourceRoot.resolve(packageDirectory)))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The directories of a parent that are Maven modules. */
    static List<String> modules(Path parent) {
        try (Stream<Path> children = Files.list(parent)) {
            return children.filter(child -> Files.exists(child.resolve("pom.xml")))
                    .map(child -> child.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Modules two levels down, which the module checks would not see. */
    static List<Path> nestedModules(Path parent) {
        try (Stream<Path> files = Files.walk(parent, 3)) {
            return files.filter(file -> file.getFileName().toString().equals("pom.xml"))
                    .filter(file -> parent.relativize(file).getNameCount() > 2)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
