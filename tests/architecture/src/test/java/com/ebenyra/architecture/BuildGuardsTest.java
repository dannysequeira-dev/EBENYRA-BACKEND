package com.ebenyra.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The guard plugins of this repository, and controlled violations of the checks that keep them. */
class BuildGuardsTest {

    private static final Path REPOSITORY = Path.of("..", "..");

    private static final String LIST = """
            <plugin><artifactId>maven-dependency-plugin</artifactId><executions><execution>
              <phase>process-test-classes</phase><goals><goal>list</goal></goals>
              <configuration><excludeTransitive>false</excludeTransitive></configuration>
            </execution></executions></plugin>""";

    private static String enforcer(String rule) {
        return """
                <plugin><artifactId>maven-enforcer-plugin</artifactId><executions><execution>
                  <goals><goal>enforce</goal></goals><configuration><rules>%s</rules></configuration>
                </execution></executions></plugin>""".formatted(rule);
    }

    private static String banning(String extra) {
        String excludes = BuildGuards.BANNED.stream()
                .map(banned -> "<exclude>" + banned + "</exclude>")
                .collect(Collectors.joining());
        return "<bannedDependencies>" + extra + "<excludes>" + excludes + "</excludes></bannedDependencies>";
    }

    private static void pom(Path directory, String properties, String plugins) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(
                directory.resolve("pom.xml"),
                "<project><properties>%s</properties><build><plugins>%s</plugins></build></project>"
                        .formatted(properties, plugins));
    }

    private static void sound(Path root) throws IOException {
        pom(root, "<java.version>25</java.version>", LIST);
        pom(root.resolve("build/pure-parent"), "", enforcer(banning("")));
        pom(root.resolve("services/a"), "", "");
    }

    @Test
    void theGuardsOfThisRepositoryAreInPlace() {
        assertThat(BuildGuards.violations(REPOSITORY)).isEmpty();
    }

    @Test
    void aSoundBuildIsAccepted(@TempDir Path root) throws IOException {
        sound(root);

        assertThat(BuildGuards.violations(root)).isEmpty();
    }

    @Test
    void anOverrideOrASkipInAModuleIsNamed(@TempDir Path root) throws IOException {
        sound(root);
        pom(root.resolve("services/a"), "<enforcer.skip>true</enforcer.skip>", LIST + enforcer(""));
        pom(root.resolve("services/b"), "<mdep.skip>true</mdep.skip><excludeGroupIds>x</excludeGroupIds>", "");
        Files.createDirectories(root.resolve(".mvn"));
        Files.writeString(root.resolve(".mvn/maven.config"), "-Denforcer.skip=true");

        assertThat(BuildGuards.violations(root))
                .containsExactlyInAnyOrder(
                        "services/a sets the guard property enforcer.skip",
                        "services/a overrides maven-dependency-plugin",
                        "services/a overrides maven-enforcer-plugin",
                        "services/b sets the guard property mdep.skip",
                        "services/b sets the guard property excludeGroupIds",
                        ".mvn/maven.config sets a property of a guard plugin");
    }

    @Test
    void aNarrowedDependencyListIsNamed(@TempDir Path root) throws IOException {
        sound(root);
        pom(root, "", LIST.replace("<excludeTransitive>false", "<excludeTransitive>true"));

        assertThat(BuildGuards.violations(root))
                .containsExactly("the root POM narrows maven-dependency-plugin with excludeTransitive=true");

        for (String missing : new String[] {"", LIST.replace("process-test-classes", "none")}) {
            pom(root, "", missing);
            assertThat(BuildGuards.violations(root))
                    .containsExactly("the root POM no longer lists dependencies at process-test-classes");
        }
    }

    @Test
    void aMissingOrWeakenedBanIsNamed(@TempDir Path root) throws IOException {
        sound(root);
        Path pure = root.resolve("build/pure-parent");

        for (String weakened : new String[] {
            enforcer(""),
            enforcer(banning("").replace("<exclude>jakarta.*</exclude>", "")),
            enforcer(banning("<searchTransitive>false</searchTransitive>"))
        }) {
            pom(pure, "", weakened);
            assertThat(BuildGuards.violations(root)).anyMatch(violation -> violation.contains("does not ban"));
        }
        pom(pure, "", enforcer(banning("<includes><include>jakarta.servlet</include></includes>")));
        assertThat(BuildGuards.violations(root))
                .containsExactly("build/pure-parent weakens maven-enforcer-plugin with includes");
        Files.delete(pure.resolve("pom.xml"));
        assertThat(BuildGuards.violations(root)).containsExactly("build/pure-parent is missing");
    }
}
