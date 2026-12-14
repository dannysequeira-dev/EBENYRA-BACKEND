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
     * The names of the service directories that contain production Java code at any depth, so that a nested module counts
     * as well as a single one.
     */
    static List<String> servicesWithCode(Path repository) {
        try (Stream<Path> services = Files.list(repository.resolve("services"))) {
            return services.filter(SourceTree::holdsProductionCode)
                    .map(service -> service.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean holdsProductionCode(Path directory) {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.map(file -> directory.relativize(file).toString().replace('\\', '/'))
                    .anyMatch(file -> file.endsWith(".java")
                            && !file.startsWith("target/")
                            && !file.contains("/target/")
                            && (file.startsWith("src/main/java/") || file.contains("/src/main/java/")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The main source root of every reactor module that has one, however deep the module lies. */
    static List<Path> mainSourceRoots(Path repository) {
        return Reactor.read(repository).keySet().stream()
                .map(module -> repository.resolve(module).resolve("src/main/java"))
                .filter(Files::isDirectory)
                .toList();
    }

    /**
     * Compiled classes of a module output that are not below the package of the module. The compiler places a class by
     * its declared package, whatever directory its source is in, so this is what the rules will judge it as.
     */
    static List<Path> classesOutside(Path classesDirectory, Path packageDirectory) {
        return filesOutside(classesDirectory, packageDirectory, ".class");
    }

    private static List<Path> filesOutside(Path root, Path packageDirectory, String suffix) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> file.toString().endsWith(suffix))
                    .filter(file -> !file.startsWith(root.resolve(packageDirectory)))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Java sources of a source root that do not live below the given package directory. */
    static List<Path> sourcesOutside(Path sourceRoot, Path packageDirectory) {
        return filesOutside(sourceRoot, packageDirectory, ".java");
    }
}
