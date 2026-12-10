package com.ebenyra.recoverycontrol.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The configuration that the database limits are written from: what stops the start, and what the migrations get. */
class RecoveryControlPropertiesTest {

    private static RecoveryControlProperties with(
            RecoveryControlProperties.Evidence evidence, RecoveryControlProperties.Tickets tickets) {
        return new RecoveryControlProperties(
                "sandbox", "local-test", List.of(), List.of(), "", null, null, evidence, tickets);
    }

    private static RecoveryControlProperties.Evidence evidence(Long runs, Long bytes, Long findings) {
        return new RecoveryControlProperties.Evidence(runs, bytes, findings);
    }

    @Test
    void absentValuesTakeTheApprovedProvisionalDefaultsAndTheMigrationsGetExactlyThose() {
        RecoveryControlProperties defaults = with(null, null);
        assertThat(defaults.migrationPlaceholders())
                .containsOnly(
                        org.assertj.core.api.Assertions.entry("evidenceMaxRunsPerScope", "20"),
                        org.assertj.core.api.Assertions.entry("evidenceMaxBytesPerIncident", "67108864"),
                        org.assertj.core.api.Assertions.entry("evidenceMaxFindingsPerIncident", "200000"),
                        org.assertj.core.api.Assertions.entry("ticketsMaxOutstandingPerScope", "5"),
                        org.assertj.core.api.Assertions.entry("ticketsMaxPerScope", "100"));
    }

    @Test
    void everyValueIsAPlainIntegerThatTheMigrationsCanBeGiven() {
        RecoveryControlProperties set =
                with(evidence(7L, 5_000_000L, 1234L), new RecoveryControlProperties.Tickets(3L, 50L));
        assertThat(set.migrationPlaceholders().values()).allMatch(value -> value.matches("[1-9][0-9]*"));
    }

    @Test
    void aValueThatIsNotPositiveOrAboveItsCeilingStopsTheStart() {
        for (RecoveryControlProperties.Evidence invalid : List.of(
                evidence(0L, null, null),
                evidence(-5L, null, null),
                evidence(101L, null, null),
                evidence(null, 0L, null),
                evidence(null, 1_048_575L, null),
                evidence(null, 268_435_457L, null),
                evidence(null, Long.MAX_VALUE, null),
                evidence(null, null, 0L),
                evidence(null, null, 1_000_001L))) {
            assertThatThrownBy(() -> with(invalid, null))
                    .as(invalid.toString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (RecoveryControlProperties.Tickets invalid : List.of(
                new RecoveryControlProperties.Tickets(0L, null),
                new RecoveryControlProperties.Tickets(-1L, null),
                new RecoveryControlProperties.Tickets(21L, null),
                new RecoveryControlProperties.Tickets(null, 0L),
                new RecoveryControlProperties.Tickets(null, 501L),
                new RecoveryControlProperties.Tickets(6L, 5L))) {
            assertThatThrownBy(() -> with(null, invalid))
                    .as(invalid.toString())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
