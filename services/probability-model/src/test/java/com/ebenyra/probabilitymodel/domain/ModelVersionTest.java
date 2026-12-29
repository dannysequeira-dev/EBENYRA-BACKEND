package com.ebenyra.probabilitymodel.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelVersionTest {

    private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");

    private final Coverage coverage = new Coverage(
            UUID.randomUUID(),
            UUID.randomUUID(),
            3,
            "REGULATION",
            "GOALS",
            UUID.randomUUID(),
            UUID.randomUUID(),
            NOW.plusSeconds(60));

    private static Distribution distribution(long denominator, Scenario... scenarios) {
        return new Distribution(denominator, List.of(scenarios));
    }

    private ModelVersion draft() {
        return ModelVersion.draft(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                coverage,
                distribution(4, new Scenario(1, 0, 1), new Scenario(0, 0, 3)),
                "synthetic",
                "test fixture");
    }

    @Test
    void theMassIsExactlyTheDenominatorAndNothingElseIsAccepted() {
        assertThatThrownBy(() -> distribution(4, new Scenario(1, 0, 3))).hasMessageContaining("add up");
        assertThatThrownBy(() -> distribution(4, new Scenario(1, 0, 5))).hasMessageContaining("add up");
        assertThatThrownBy(() -> distribution(4, new Scenario(1, 0, 0), new Scenario(0, 0, 4)))
                .hasMessageContaining("positive");
        assertThatThrownBy(() -> distribution(4, new Scenario(1, 0, Long.MAX_VALUE), new Scenario(0, 0, 4)))
                .hasMessageContaining("add up");
        assertThatThrownBy(() -> distribution(4, new Scenario(1, 0, 2), new Scenario(1, 0, 2)))
                .hasMessageContaining("stated once");
        assertThatThrownBy(() -> distribution(1, new Scenario(-1, 0, 1))).hasMessageContaining("count");
        assertThatThrownBy(() -> distribution(1, new Scenario(0, Distribution.MAX_COUNT + 1, 1)))
                .hasMessageContaining("count");
        assertThatThrownBy(() -> distribution(0, new Scenario(0, 0, 1))).hasMessageContaining("denominator");
        assertThatThrownBy(() -> new Distribution(1, List.of())).hasMessageContaining("scenarios");
    }

    @Test
    void theOrderInWhichScenariosAreStatedChangesNeitherTheValueNorTheHash() {
        Random random = new Random(11);
        for (int round = 0; round < 50; round++) {
            List<Scenario> scenarios = new ArrayList<>();
            long total = 0;
            for (int home = 0; home <= random.nextInt(6); home++) {
                long weight = 1 + random.nextInt(1_000);
                scenarios.add(new Scenario(home, random.nextInt(9), weight));
                total += weight;
            }
            Distribution first = new Distribution(total, scenarios);
            Collections.shuffle(scenarios, random);
            Distribution second = new Distribution(total, scenarios);

            assertThat(second).isEqualTo(first);
            assertThat(second.hash(coverage)).isEqualTo(first.hash(coverage));
        }
    }

    @Test
    void aVersionIsUsableOnlyApprovedCurrentAndForTheRevisionThatItCovers() {
        ModelVersion draft = draft();
        assertThatThrownBy(() -> draft.requireUsable(3, NOW)).hasMessageContaining("not APPROVED");
        assertThatThrownBy(() -> draft.approved(NOW)).hasMessageContaining("not VALIDATED");
        ModelVersion approved = draft.validated(NOW).approved(NOW);

        approved.requireUsable(3, NOW);
        assertThat(approved.revision()).isEqualTo(3);
        assertThat(approved.artifactHash()).isEqualTo(draft.artifactHash());
        assertThatThrownBy(() -> approved.requireUsable(4, NOW)).hasMessageContaining("another revision");
        assertThatThrownBy(() -> approved.requireUsable(3, coverage.validUntil()))
                .hasMessageContaining("expired");
        ModelVersion retired = approved.retired();
        assertThatThrownBy(() -> retired.requireUsable(3, NOW)).hasMessageContaining("retired");
        assertThatThrownBy(retired::retired).hasMessageContaining("already retired");
    }
}
