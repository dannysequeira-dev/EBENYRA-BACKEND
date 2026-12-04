package com.ebenyra.reconciliation.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class HttpRecoveryEvidenceTest {

    private static final String DIGEST = "a".repeat(64);

    @Test
    void onlyTheReceiptOfTheSameStatementMeansThatItWasKept() {
        assertThat(HttpRecoveryEvidence.judge(200, Map.of("digest", DIGEST), DIGEST)
                        .kept())
                .isTrue();
    }

    @Test
    void aRedirectAnEmptyAnswerOrAReceiptOfOtherBytesIsNeverKept() {
        assertThat(HttpRecoveryEvidence.judge(302, null, DIGEST).kept()).isFalse();
        assertThat(HttpRecoveryEvidence.judge(204, null, DIGEST).kept()).isFalse();
        assertThat(HttpRecoveryEvidence.judge(200, null, DIGEST).kept()).isFalse();
        assertThat(HttpRecoveryEvidence.judge(200, Map.of(), DIGEST).kept()).isFalse();
        assertThat(HttpRecoveryEvidence.judge(200, Map.of("digest", "b".repeat(64)), DIGEST)
                        .kept())
                .isFalse();
        assertThat(HttpRecoveryEvidence.judge(204, null, DIGEST).detail()).isEqualTo("UNEXPECTED_204");
    }
}
