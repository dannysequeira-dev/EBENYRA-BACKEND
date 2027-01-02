package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * No migration is changed, lost, added or duplicated while modules move (spec 008). A migration is known by
 * {@code db/<service>/<file>}, wherever its module lies, and its bytes must be those of the recorded manifest. The
 * files are read from the source tree, so the result does not depend on what was compiled or installed.
 */
class FlywayHistoryTest {

    /** The module directory of this test is the working directory. */
    private static final Path REPOSITORY = Path.of("..", "..");

    private static final Path MANIFEST =
            REPOSITORY.resolve("specs/008-adr-026-modular-migration/evidence/flyway-sha256.txt");

    private static final int MIGRATIONS = 57;

    /** The migrations that Spec 010 adds, recorded apart so that the earlier history stays byte-identical. */
    private static final Path ADDED = REPOSITORY.resolve("specs/010-sports-events-markets/evidence/flyway-sha256.txt");

    private static final int ADDED_MIGRATIONS = 3;

    /** The migrations that Spec 011 adds. */
    private static final Path ADDED_011 =
            REPOSITORY.resolve("specs/011-odds-pricing-realtime/evidence/flyway-sha256.txt");

    private static final int ADDED_011_MIGRATIONS = 71;

    /** The migrations that Spec 012 adds. */
    private static final Path ADDED_012 =
            REPOSITORY.resolve("specs/012-identity-access-tenancy/evidence/flyway-sha256.txt");

    private static final int ADDED_012_MIGRATIONS = 11;

    private static final Pattern KEY = Pattern.compile("(?:^|/)src/main/resources/(db/[^/]+/[^/]+\\.sql)$");

    private static final Set<String> SKIPPED = Set.of("target", ".git", "graphify-out", "node_modules");

    private record Migration(String path, String digest) {}

    /** What differs between the manifest and the tree; empty when they state the same history. */
    private static List<String> differences(List<Migration> recorded, List<Migration> present) {
        List<String> differences = new ArrayList<>();
        Map<String, String> expected = keyed("manifest", recorded, differences);
        Map<String, String> actual = keyed("tree", present, differences);
        expected.forEach((key, digest) -> {
            if (!actual.containsKey(key)) {
                differences.add("missing " + key);
            } else if (!actual.get(key).equals(digest)) {
                differences.add("changed " + key);
            }
        });
        actual.keySet().stream()
                .filter(key -> !expected.containsKey(key))
                .forEach(key -> differences.add("extra " + key));
        return differences;
    }

    private static Map<String, String> keyed(String source, List<Migration> migrations, List<String> differences) {
        Map<String, String> keyed = new TreeMap<>();
        for (Migration migration : migrations) {
            Matcher matcher = KEY.matcher(migration.path());
            if (!matcher.find()) {
                differences.add("not a migration path in the " + source + ": " + migration.path());
            } else if (keyed.put(matcher.group(1), migration.digest()) != null) {
                differences.add("duplicate in the " + source + ": " + matcher.group(1));
            }
        }
        return keyed;
    }

    private static List<Migration> manifest(Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .map(line -> line.split(" [ *]", 2))
                .map(parts -> new Migration(parts[1], parts[0]))
                .toList();
    }

    private static List<Migration> tree() throws IOException {
        List<Migration> found = new ArrayList<>();
        Files.walkFileTree(REPOSITORY, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                return !directory.equals(REPOSITORY) && SKIPPED.contains(String.valueOf(directory.getFileName()))
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String path = REPOSITORY.relativize(file).toString().replace('\\', '/');
                if (KEY.matcher(path).find()) {
                    found.add(new Migration(path, sha256(file)));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    private static String sha256(Path file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void everyRecordedMigrationIsPresentUnchangedAndAlone() throws IOException {
        List<Migration> earlier = manifest(MANIFEST);
        List<Migration> added = manifest(ADDED);
        List<Migration> latest = manifest(ADDED_011);
        List<Migration> identity = manifest(ADDED_012);
        List<Migration> present = tree();

        assertThat(earlier).hasSize(MIGRATIONS);
        assertThat(added).hasSize(ADDED_MIGRATIONS);
        List<Migration> recorded = new ArrayList<>(earlier);
        assertThat(latest).hasSize(ADDED_011_MIGRATIONS);
        recorded.addAll(added);
        recorded.addAll(latest);
        assertThat(identity).hasSize(ADDED_012_MIGRATIONS);
        recorded.addAll(identity);
        assertThat(present).hasSize(MIGRATIONS + ADDED_MIGRATIONS + ADDED_011_MIGRATIONS + ADDED_012_MIGRATIONS);
        assertThat(differences(recorded, present)).isEmpty();
    }

    /** The controlled negative: each kind of difference is found, and a moved module is not one. */
    @Test
    void theComparisonFindsEveryKindOfDifference() {
        List<Migration> recorded = List.of(
                new Migration("services/a/src/main/resources/db/a/V1__one.sql", "1"),
                new Migration("services/a/src/main/resources/db/a/V2__two.sql", "2"),
                new Migration("services/a/src/main/resources/db/a/V3__three.sql", "3"));
        String moved = "services/a/a-container/src/main/resources/db/a/";

        assertThat(differences(
                        recorded,
                        List.of(
                                new Migration(moved + "V1__one.sql", "1"),
                                new Migration(moved + "V2__two.sql", "2"),
                                new Migration(moved + "V3__three.sql", "3"))))
                .isEmpty();
        assertThat(differences(
                        recorded,
                        List.of(
                                new Migration(moved + "V1__one.sql", "1"),
                                new Migration("services/b/src/main/resources/db/a/V1__one.sql", "1"),
                                new Migration(moved + "V2__two.sql", "changed"),
                                new Migration(moved + "V4__four.sql", "4"))))
                .containsExactlyInAnyOrder(
                        "duplicate in the tree: db/a/V1__one.sql",
                        "changed db/a/V2__two.sql",
                        "missing db/a/V3__three.sql",
                        "extra db/a/V4__four.sql");
    }
}
