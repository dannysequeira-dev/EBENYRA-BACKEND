package com.ebenyra.reconciliation.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Map;
import java.util.UUID;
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

    @Test
    void onlyACodedProblemDocumentIsARefusal() {
        assertThat(HttpRecoveryEvidence.failure(400, Map.of("code", "STATEMENT_CONFLICT"))
                        .detail())
                .isEqualTo("REFUSED_400");
        assertThat(HttpRecoveryEvidence.failure(409, Map.of("code", "X")).detail())
                .isEqualTo("REFUSED_409");
        assertThat(HttpRecoveryEvidence.failure(400, Map.of("title", "Bad")).detail())
                .isEqualTo("UNAVAILABLE_400");
        assertThat(HttpRecoveryEvidence.failure(400, null).detail()).isEqualTo("UNAVAILABLE_400");
    }

    @Test
    void aProxyAnswerIsAnOutageThatCanBeTriedAgain() {
        assertThat(HttpRecoveryEvidence.failure(408, null).detail()).isEqualTo("UNAVAILABLE_408");
        assertThat(HttpRecoveryEvidence.failure(429, null).detail()).isEqualTo("UNAVAILABLE_429");
        assertThat(HttpRecoveryEvidence.failure(401, null).detail()).isEqualTo("UNAVAILABLE_401");
        assertThat(HttpRecoveryEvidence.failure(503, Map.of("code", "X")).detail())
                .isEqualTo("UNAVAILABLE_503");
        assertThat(HttpRecoveryEvidence.failure(401, null).kept()).isFalse();
    }

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());

    private static Map<String, Object> ticket(Object incident, Object scope, Object sequence) {
        return Map.of("incidentId", incident, "scope", scope, "runSequence", sequence);
    }

    @Test
    void onlyATicketOfThisIncidentAndThisScopeIsATicket() {
        String scope = SCOPE.tenantId() + "." + SCOPE.bookId();

        var issued = HttpRecoveryEvidence.judgeTicket(200, ticket(INCIDENT.toString(), scope, 4), INCIDENT, SCOPE);
        assertThat(issued.issued()).isTrue();
        assertThat(issued.sequence()).isEqualTo(4);

        for (Map<String, Object> wrong : java.util.List.of(
                ticket(UUID.randomUUID().toString(), scope, 4),
                ticket(INCIDENT.toString(), "other.scope", 4),
                ticket(INCIDENT.toString(), scope, 0),
                ticket(INCIDENT.toString(), scope, -1),
                ticket(INCIDENT.toString(), scope, 1.5),
                ticket(INCIDENT.toString(), scope, "4"),
                Map.<String, Object>of("incidentId", INCIDENT.toString(), "scope", scope))) {
            assertThat(HttpRecoveryEvidence.judgeTicket(200, wrong, INCIDENT, SCOPE)
                            .issued())
                    .as(wrong.toString())
                    .isFalse();
        }
        assertThat(HttpRecoveryEvidence.judgeTicket(200, null, INCIDENT, SCOPE).issued())
                .isFalse();
        assertThat(HttpRecoveryEvidence.judgeTicket(302, null, INCIDENT, SCOPE).detail())
                .isEqualTo("UNEXPECTED_302");
    }
}
