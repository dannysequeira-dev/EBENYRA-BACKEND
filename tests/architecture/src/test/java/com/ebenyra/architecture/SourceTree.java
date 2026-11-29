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

    /** Names of the service directories that contain production Java code. */
    static List<String> servicesWithCode(Path repository) {
        try (Stream<Path> services = Files.list(repository.resolve("services"))) {
            return services.filter(service -> Files.isDirectory(service.resolve("src/main/java")))
                    .map(service -> service.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Path> mainSourceRoots(Path repository) {
        return Stream.of("libs", "services")
                .flatMap(group -> {
                    try (Stream<Path> modules = Files.list(repository.resolve(group))) {
                        return modules
                                .map(module -> module.resolve("src/main/java"))
                                .filter(Files::isDirectory)
                                .toList()
                                .stream();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .toList();
    }
}
