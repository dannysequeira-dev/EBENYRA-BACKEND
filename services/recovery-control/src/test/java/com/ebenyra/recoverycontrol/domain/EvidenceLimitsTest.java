package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The technical limits on the evidence of one incident: their defaults and what is not a limit. */
class EvidenceLimitsTest {

    @Test
    void theDefaultsAreTheDocumentedTechnicalLimits() {
        EvidenceLimits defaults = EvidenceLimits.defaults();
        assertThat(defaults.maxRunsPerScope()).isEqualTo(20);
        assertThat(defaults.maxBytesPerIncident()).isEqualTo(64L * 1024 * 1024);
        assertThat(defaults.maxFindingsPerIncident()).isEqualTo(200_000);
        assertThat(EvidenceLimits.MAX_STATEMENT_BYTES).isEqualTo(1_048_576);
    }

    @Test
    void aLimitThatCouldRefuseEverythingIsNotALimit() {
        assertThatThrownBy(() -> new EvidenceLimits(0, 1L << 26, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(1, 1L << 26, 0)).isInstanceOf(IllegalArgumentException.class);
        // An incident must be able to hold one statement of the largest size.
        assertThatThrownBy(() -> new EvidenceLimits(1, EvidenceLimits.MAX_STATEMENT_BYTES - 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new EvidenceLimits(1, EvidenceLimits.MAX_STATEMENT_BYTES, 1).maxRunsPerScope())
                .isEqualTo(1);
    }

    @Test
    void aLimitAboveItsHardCeilingIsNotALimitEitherBecauseItCouldSwitchTheProtectionOff() {
        assertThat(new EvidenceLimits(
                                EvidenceLimits.CEILING_RUNS_PER_SCOPE,
                                EvidenceLimits.CEILING_BYTES_PER_INCIDENT,
                                EvidenceLimits.CEILING_FINDINGS_PER_INCIDENT)
                        .maxRunsPerScope())
                .isEqualTo(100);
        assertThatThrownBy(() -> new EvidenceLimits(EvidenceLimits.CEILING_RUNS_PER_SCOPE + 1, 1L << 26, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(1, EvidenceLimits.CEILING_BYTES_PER_INCIDENT + 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(1, 1L << 26, EvidenceLimits.CEILING_FINDINGS_PER_INCIDENT + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvidenceLimits(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
