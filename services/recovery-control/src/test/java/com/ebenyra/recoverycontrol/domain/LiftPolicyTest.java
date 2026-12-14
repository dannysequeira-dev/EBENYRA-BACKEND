package com.ebenyra.recoverycontrol.domain;

import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** The two-of-two decision for a lift on its own: what counts, and each refusal. */
class LiftPolicyTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-0000000000e5");
    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");
    private static final ControlIdentity IDENTITY = new ControlIdentity("sandbox", "local-test");
    private static final Signer FIRST = signer();
    private static final Signer SECOND = signer();

    private static final LiftStatements.Request REQUEST = new LiftStatements.Request(
            "sandbox",
            "local-test",
            ID.toString(),
            2,
            UUID.randomUUID().toString(),
            1,
            "finding-1",
            UUID.randomUUID() + "." + UUID.randomUUID(),
            "OPERATION",
            UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),
            "a".repeat(64),
            "b".repeat(64),
            "c".repeat(64),
            LiftStatements.ORIGINAL_INTENT_RESOLVED,
            "run-2",
            2,
            "d".repeat(64),
            1,
            "9:" + "e".repeat(64));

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
                NOW.plusSeconds(3600 * 5));
    }

    private static ApprovalContext context(Set<KeyReference> revoked, Instant now, AuthorityKey... keys) {
        RecoveryIncident incident = new RecoveryIncident(
                ID,
                new RecoveryEpoch(2),
                RecoveryPhase.RECONCILING,
                "reason",
                "operator",
                NOW,
                Optional.of(RestoreDeclaration.nothing()),
                Optional.empty());
        ControlHead head = new ControlHead(
                IDENTITY,
                new RecoveryEpoch(2),
                CheckpointSequence.NONE,
                RecoveryPhase.RECONCILING,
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
        return new ApprovalContext(head, incident, trust, revoked, now);
    }

    private static ApprovalContext context(AuthorityKey... keys) {
        return context(Set.of(), NOW, keys);
    }

    private static SignedLiftApproval approval(
            LiftStatements.Request request,
            AuthorityKey key,
            Signer signer,
            String nonce,
            Instant issued,
            Instant expires,
            int trustVersion) {
        byte[] bytes = LiftStatements.Approval.bytes(
                request,
                key.role().name(),
                key.principalId(),
                key.subject(),
                key.keyId(),
                key.keyVersion(),
                trustVersion,
                nonce,
                issued,
                expires);
        return new SignedLiftApproval(LiftStatements.Approval.parse(bytes), signer.sign(bytes));
    }

    private static SignedLiftApproval approval(AuthorityKey key, Signer signer, String nonce) {
        return approval(REQUEST, key, signer, nonce, NOW.minusSeconds(60), NOW.plusSeconds(3600), 1);
    }

    private static void assertRefused(String code, Runnable attempt) {
        assertThatThrownBy(attempt::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    private final AuthorityKey technical = key("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", FIRST);
    private final AuthorityKey financial = key("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", SECOND);

    @Test
    void oneTechnicalAndOneFinancialApprovalOfTwoPeopleAuthorizeTheLift() {
        SignedLiftApproval first = approval(technical, FIRST, "1".repeat(32));
        SignedLiftApproval second = approval(financial, SECOND, "2".repeat(32));

        LiftDecision decision =
                ApprovalPolicy.authorizeLift(List.of(second, first), REQUEST, context(technical, financial));

        assertThat(decision.requestDigest()).isEqualTo(REQUEST.digest());
        assertThat(decision.technicalDigest()).isEqualTo(first.statement().digest());
        assertThat(decision.financialDigest()).isEqualTo(second.statement().digest());
        assertThat(decision.approvalsDigest())
                .isEqualTo(ApprovalPolicy.digestOf(
                        List.of(first.statement().digest(), second.statement().digest())));
    }

    @Test
    void oneRoleTwiceOrOneApprovalAloneNeverAuthorizes() {
        ApprovalContext context = context(technical, financial);
        SignedLiftApproval first = approval(technical, FIRST, "1".repeat(32));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID", () -> ApprovalPolicy.authorizeLift(List.of(first), REQUEST, context));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.authorizeLift(
                        List.of(first, approval(technical, FIRST, "3".repeat(32))), REQUEST, context));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.authorizeLift(
                        List.of(
                                first,
                                approval(financial, SECOND, "2".repeat(32)),
                                approval(financial, SECOND, "4".repeat(32))),
                        REQUEST,
                        context));
    }

    @Test
    void onePersonOrOneKeyNeverStandsForBothAuthorities() {
        for (AuthorityKey other : List.of(
                key("alice", "subject-b", AuthorityRole.FINANCIAL, "key-b", SECOND),
                key("bob", "SUBJECT-A", AuthorityRole.FINANCIAL, "key-b", SECOND),
                key("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", FIRST))) {
            Signer signer = other.keyDigest().equals(FIRST.fingerprint()) ? FIRST : SECOND;
            assertRefused(
                    "RECOVERY_AUTHORIZATION_INVALID",
                    () -> ApprovalPolicy.authorizeLift(
                            List.of(
                                    approval(technical, FIRST, "1".repeat(32)),
                                    approval(other, signer, "2".repeat(32))),
                            REQUEST,
                            context(technical, other)));
        }
    }

    @Test
    void theTwoApprovalsNeverStateTheSameNonce() {
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.authorizeLift(
                        List.of(
                                approval(technical, FIRST, "1".repeat(32)),
                                approval(financial, SECOND, "1".repeat(32))),
                        REQUEST,
                        context(technical, financial)));
    }

    private static LiftStatements.Request with(String name, String value) {
        List<CanonicalStatement.Field> fields = REQUEST.statement(LiftStatements.Request.TYPE).fields().stream()
                .map(field -> field.name().equals(name) ? new CanonicalStatement.Field(name, value) : field)
                .toList();
        return LiftStatements.Request.parse(new CanonicalStatement(LiftStatements.Request.TYPE, fields).bytes());
    }

    @Test
    void anApprovalOfAnyOtherFieldThanTheOnesTheEvidenceGivesIsRefused() {
        ApprovalContext context = context(technical, financial);
        List<UnaryOperator<LiftStatements.Request>> changes = List.of(
                r -> with("environment", "other"),
                r -> with("deployment", "other"),
                r -> with("incident", UUID.randomUUID().toString()),
                r -> with("epoch", "3"),
                r -> with("quarantine-incident", UUID.randomUUID().toString()),
                r -> with("quarantine-epoch", "2"),
                r -> with("finding-id", "finding-2"),
                r -> with("scope", "x.y"),
                r -> with("category", "RESERVATION"),
                r -> with("quarantine-subject", UUID.randomUUID().toString()),
                r -> with("expected-operation", UUID.randomUUID().toString()),
                r -> with("intent-hash", "0".repeat(64)),
                r -> with("quarantine-proposal", "0".repeat(64)),
                r -> with("quarantine-applied-digest", "0".repeat(64)),
                r -> with("basis-run-id", "run-9"),
                r -> with("basis-run-sequence", "9"),
                r -> with("basis-run-digest", "0".repeat(64)),
                r -> with("basis-checkpoint-sequence", "9"),
                r -> with("control-head", "10:" + "0".repeat(64)));
        for (UnaryOperator<LiftStatements.Request> change : changes) {
            LiftStatements.Request other = change.apply(REQUEST);
            assertThatThrownBy(() -> ApprovalPolicy.requireValidLift(
                            approval(
                                    other,
                                    technical,
                                    FIRST,
                                    "1".repeat(32),
                                    NOW.minusSeconds(60),
                                    NOW.plusSeconds(60),
                                    1),
                            REQUEST,
                            context))
                    .as("approval of %s", other)
                    .isInstanceOf(Problem.class);
        }
    }

    @Test
    void anApprovalOfAnotherBasisOfTheSameQuarantineIsStaleAndOneOfAnotherQuarantineIsInvalid() {
        ApprovalContext context = context(technical, financial);
        SignedLiftApproval moved = approval(
                with("basis-run-id", "run-3"),
                technical,
                FIRST,
                "1".repeat(32),
                NOW.minusSeconds(60),
                NOW.plusSeconds(60),
                1);
        assertRefused("LIFT_REQUEST_STALE", () -> ApprovalPolicy.requireValidLift(moved, REQUEST, context));
        SignedLiftApproval other = approval(
                with("intent-hash", "0".repeat(64)),
                technical,
                FIRST,
                "1".repeat(32),
                NOW.minusSeconds(60),
                NOW.plusSeconds(60),
                1);
        assertRefused("RECOVERY_AUTHORIZATION_INVALID", () -> ApprovalPolicy.requireValidLift(other, REQUEST, context));
    }

    @Test
    void anApprovalOfAnotherTrustDocumentKeyOrRoleIsRefused() {
        ApprovalContext context = context(technical, financial);
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(
                        approval(
                                REQUEST,
                                technical,
                                FIRST,
                                "1".repeat(32),
                                NOW.minusSeconds(60),
                                NOW.plusSeconds(60),
                                2),
                        REQUEST,
                        context));
        // A technical key that signs as FINANCIAL: the trust document gives it another role.
        AuthorityKey impostor = key("alice", "subject-a", AuthorityRole.FINANCIAL, "key-a", FIRST);
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(approval(impostor, FIRST, "1".repeat(32)), REQUEST, context));
        // Signed with a key that is not the one the document lists.
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(approval(technical, SECOND, "1".repeat(32)), REQUEST, context));
    }

    @Test
    void anExpiredApprovalARevokedKeyAndAFutureIssueAreRefused() {
        SignedLiftApproval good = approval(technical, FIRST, "1".repeat(32));
        assertRefused(
                "APPROVAL_EXPIRED",
                () -> ApprovalPolicy.requireValidLift(
                        good, REQUEST, context(Set.of(), NOW.plusSeconds(3600 + 121), technical, financial)));
        assertRefused(
                "KEY_REVOKED",
                () -> ApprovalPolicy.requireValidLift(
                        good, REQUEST, context(Set.of(new KeyReference("key-a", 1)), NOW, technical, financial)));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(
                        approval(
                                REQUEST,
                                technical,
                                FIRST,
                                "1".repeat(32),
                                NOW.plusSeconds(600),
                                NOW.plusSeconds(1200),
                                1),
                        REQUEST,
                        context(technical, financial)));
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(
                        approval(
                                REQUEST,
                                technical,
                                FIRST,
                                "1".repeat(32),
                                NOW.minusSeconds(60),
                                NOW.plusSeconds(25 * 3600),
                                1),
                        REQUEST,
                        context(technical, financial)));
    }

    @Test
    void anApprovalOfAnotherIncidentOrEpochIsRefusedWhateverElseHolds() {
        // The request is built for ID/epoch 2; the context here is of another incident.
        RecoveryIncident another = new RecoveryIncident(
                UUID.randomUUID(),
                new RecoveryEpoch(2),
                RecoveryPhase.RECONCILING,
                "reason",
                "operator",
                NOW,
                Optional.of(RestoreDeclaration.nothing()),
                Optional.empty());
        ApprovalContext base = context(technical, financial);
        ApprovalContext context = new ApprovalContext(base.head(), another, base.trust(), Set.of(), NOW);
        assertRefused(
                "RECOVERY_AUTHORIZATION_INVALID",
                () -> ApprovalPolicy.requireValidLift(approval(technical, FIRST, "1".repeat(32)), REQUEST, context));
    }
}
