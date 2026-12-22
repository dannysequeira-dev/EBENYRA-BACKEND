package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.recoverytrust.OpeningFixture;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which phase of a verified lease allows which admission mode, for the modes that recovery adds (ADR-021, ADR-024). */
class FenceLeaseAdmissionTest {

    private static final List<String> PHASES = List.of(
            "LEGACY", "FENCING", "FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION", "OPEN");

    private static FenceLease lease(String phase) {
        return new FenceLease(new OpeningFixture().plain("a".repeat(32), 2, phase), Long.MAX_VALUE);
    }

    @Test
    void theLiftModeIsAllowedInTheReconciliationPhaseAndInNoOther() {
        for (String phase : PHASES) {
            assertThat(lease(phase).permits(AdmissionMode.LIFT))
                    .as("LIFT in %s", phase)
                    .isEqualTo(phase.equals("RECONCILING"));
        }
    }

    @Test
    void theLiftModeIsNeverAllowedWhereNormalWorkIs() {
        for (String phase : List.of("LEGACY", "OPEN")) {
            assertThat(lease(phase).permits(AdmissionMode.LIFT)).isFalse();
            assertThat(lease(phase).permits(AdmissionMode.REGULAR)).isTrue();
        }
        // Quarantining and lifting are admitted in the same phase, and in that one only.
        for (String phase : PHASES) {
            assertThat(lease(phase).permits(AdmissionMode.LIFT))
                    .isEqualTo(lease(phase).permits(AdmissionMode.QUARANTINE));
        }
    }
}
