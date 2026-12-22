package com.ebenyra.recoverycontrol.domain;

import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The two-of-two decision on its own. It also refuses what a trust document can never state, so that
 * the decision does not rest on the document alone.
 */
class ApprovalPolicyTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-0000000000e3");
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final ControlIdentity IDENTITY = new ControlIdentity("sandbox", "local-test");
    private static final String EVIDENCE = "d".repeat(64);
    private static final String HEAD = "9:" + "c".repeat(64);

    private static final Signer FIRST = signer();
    private static final Signer SECOND = signer();

    private static AuthorityKey key(String principal, String subject, AuthorityRole role, String keyId, Signer signer) {
        return new AuthorityKey(
                principal,
                subject,
                role,
                keyId,
                1,
                signer.publicKey(),
                signer.fingerprint(),
                NOW.minusSeconds(60),
                NOW.plusSeconds(60));
    }

    private static ApprovalContext context(AuthorityKey... keys) {
        RecoveryIncident incident = new RecoveryIncident(
                ID,
                new RecoveryEpoch(1),
                RecoveryPhase.AWAITING_AUTHORIZATION,
                "reason",
                "operator",
                NOW,
                Optional.of(RestoreDeclaration.nothing()),
                Optional.of(new EvidenceFreeze(EVIDENCE, HEAD)));
        ControlHead head = new ControlHead(
                IDENTITY,
                new RecoveryEpoch(1),
                CheckpointSequence.NONE,
                RecoveryPhase.AWAITING_AUTHORIZATION,
                false,
                Optional.of(ID),
                1);
        TrustDocument trust = new TrustDocument(
                "sandbox",
                "local-test",
                1,
                TrustDocument.NO_PREVIOUS,
                List.of(keys),
                Optional.empty(),
                Digests.sha256Hex("trust"));
        return new ApprovalContext(head, incident, trust, Set.of(), NOW);
    }

    private static KeptApproval approval(AuthorityKey key, Signer signer) {
        List<String> values = List.of(
                "environment",
                "sandbox",
                "deployment",
                "local-test",
                "action",
                "REOPEN",
                "incident",
                ID.toString(),
                "epoch",
                "1",
                "checkpoint-sequence",
                "0",
                "checkpoint-digest",
                "-",
                "evidence-digest",
                EVIDENCE,
                "control-head",
                HEAD,
                "role",
                key.role().name(),
                "principal",
                key.principalId(),
                "subject",
                key.subject(),
                "key-id",
                key.keyId(),
                "key-version",
                "1",
                "trust-version",
                "1",
                "nonce",
                Digests.sha256Hex(UUID.randomUUID().toString()).substring(0, 32),
                "issued-at",
                "2026-06-01T11:59:00Z",
                "expires-at",
                "2026-06-01T13:00:00Z");
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        for (int i = 0; i < values.size(); i += 2) {
            fields.add(new CanonicalStatement.Field(values.get(i), values.get(i + 1)));
        }
        byte[] bytes = new CanonicalStatement(ApprovalStatement.TYPE, fields).bytes();
        return new KeptApproval(
                UUID.randomUUID(), new SignedApproval(ApprovalStatement.parse(bytes), signer.sign(bytes)));
    }

    private static void assertNotAuthorized(List<KeptApproval> approvals, ApprovalContext context) {
        assertThatThrownBy(() -> ApprovalPolicy.authorize(approvals, context))
                .isInstanceOfSatisfying(
                        Problem.class,
                        problem -> assertThat(problem.code()).isEqualTo("RECOVERY_AUTHORIZATION_INVALID"));
    }

    @Test
    void oneTechnicalAndOneFinancialApprovalOfTwoPeopleAuthorize() {
        AuthorityKey technical = key("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", FIRST);
        AuthorityKey financial = key("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", SECOND);
        KeptApproval first = approval(technical, FIRST);
        KeptApproval second = approval(financial, SECOND);
        ApprovalContext context = context(technical, financial);

        ReopenAuthorization authorization = ApprovalPolicy.authorize(List.of(second, first), context);

        assertThat(authorization.digest())
                .isEqualTo(ApprovalPolicy.digestOf(List.of(
                        first.approval().statement().digest(),
                        second.approval().statement().digest())));
        assertThat(context.incident().reopen(authorization).phase()).isEqualTo(RecoveryPhase.OPEN);
        assertNotAuthorized(List.of(first), context);
        assertNotAuthorized(List.of(first, approval(technical, FIRST)), context);
        assertNotAuthorized(List.of(first, second, approval(financial, SECOND)), context);
    }

    @Test
    void onePersonOrOneKeyNeverStandsForBothAuthorities() {
        AuthorityKey technical = key("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", FIRST);
        for (AuthorityKey other : List.of(
                key("alice", "subject-b", AuthorityRole.FINANCIAL, "key-b", SECOND),
                key("bob", "subject-a", AuthorityRole.FINANCIAL, "key-b", SECOND),
                key("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", FIRST))) {
            Signer signer = other.keyDigest().equals(FIRST.fingerprint()) ? FIRST : SECOND;
            assertNotAuthorized(
                    List.of(approval(technical, FIRST), approval(other, signer)), context(technical, other));
        }
    }

    @Test
    void anAuthorizationCoversOnlyItsOwnFrozenIncident() {
        AuthorityKey technical = key("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", FIRST);
        AuthorityKey financial = key("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", SECOND);
        ApprovalContext context = context(technical, financial);
        ReopenAuthorization authorization =
                ApprovalPolicy.authorize(List.of(approval(technical, FIRST), approval(financial, SECOND)), context);
        RecoveryIncident incident = context.incident();

        for (RecoveryIncident other : List.of(
                new RecoveryIncident(
                        UUID.randomUUID(),
                        incident.epoch(),
                        incident.phase(),
                        "reason",
                        "operator",
                        NOW,
                        incident.declaration(),
                        incident.freeze()),
                new RecoveryIncident(
                        ID,
                        new RecoveryEpoch(2),
                        incident.phase(),
                        "reason",
                        "operator",
                        NOW,
                        incident.declaration(),
                        incident.freeze()),
                new RecoveryIncident(
                        ID,
                        incident.epoch(),
                        incident.phase(),
                        "reason",
                        "operator",
                        NOW,
                        incident.declaration(),
                        Optional.of(new EvidenceFreeze("e".repeat(64), HEAD))),
                incident.unfreeze())) {
            assertThatThrownBy(() -> other.reopen(authorization))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_PHASE_BLOCKED"));
        }
    }
}
