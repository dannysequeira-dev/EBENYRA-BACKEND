package com.ebenyra.tradingoperations.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FamilyConfigTest {

    private static FamilyConfig family(boolean enabled, int above, int below, String increment) {
        return family(enabled, above, below, increment, null, null);
    }

    private static FamilyConfig family(
            boolean enabled, int above, int below, String increment, String minLine, String maxLine) {
        return new FamilyConfig(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "REGULATION",
                "",
                1,
                enabled,
                above,
                below,
                increment,
                minLine,
                maxLine,
                UUID.randomUUID(),
                "trader",
                "test",
                Instant.EPOCH);
    }

    @Test
    void linesStandAroundTheMainLineInItsSteps() {
        assertThat(family(true, 3, 3, "0.25").alternates("-0.50"))
                .containsExactly("-1.25", "-1", "-0.75", "-0.25", "0", "0.25");
        assertThat(family(true, 1, 3, "0.5").alternates("2.5")).containsExactly("1", "1.5", "2", "3");
        assertThat(family(true, 2, 0, "1.00").alternates("-3.5")).containsExactly("-2.5", "-1.5");
    }

    @Test
    void theMainLineMovesTheFamilyAndBoundsOnlyCutIt() {
        assertThat(family(true, 2, 2, "0.5").alternates("10")).containsExactly("9", "9.5", "10.5", "11");
        assertThat(family(true, 2, 2, "0.5", "9.5", "10.5").alternates("10")).containsExactly("9.5", "10.5");
        assertThat(family(false, 2, 2, "0.5").alternates("10")).isEqualTo(List.of());
    }

    @Test
    void aConfigurationThatCannotBeHonouredIsRefused() {
        for (FamilyConfig wrong : List.of(
                family(true, 25, 25, "0.5"),
                family(true, -1, 1, "0.5"),
                family(true, 1, 1, "0.1"),
                family(true, 1, 1, "0"),
                family(true, 1, 1, "-0.5"),
                family(true, 1, 1, "1e3"),
                family(true, 1, 1, "0.5", "3", "2"))) {
            assertThatThrownBy(wrong::requireWellFormed).hasFieldOrPropertyWithValue("code", "INVALID_FAMILY");
        }
        assertThatThrownBy(() -> family(true, 1, 1, "0.5").alternates("2.1"))
                .hasFieldOrPropertyWithValue("code", "INVALID_FAMILY");
    }

    @Test
    void familiesDifferByEveryConditionButTheLine() {
        assertThat(FamilyConfig.conditionsOf(Map.of("line", "2.5", "team", "a", "stat", "GOALS")))
                .isEqualTo("stat=GOALS;team=a");
    }
}
