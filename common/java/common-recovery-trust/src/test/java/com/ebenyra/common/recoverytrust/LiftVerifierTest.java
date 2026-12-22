package com.ebenyra.common.recoverytrust;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** Each refusal of the verification that Transactions makes of a lift, against its own roots and state key. */
class LiftVerifierTest {

    private static final Instant NOW = Instant.parse("2020-06-01T12:00:00Z");

    /** A lift whose parts a test can change one at a time. */
    private static final class Lift {
        final OpeningFixture fixture = new OpeningFixture();
        LiftStatements.Request request = new LiftStatements.Request(
                OpeningFixture.ENVIRONMENT,
                OpeningFixture.DEPLOYMENT,
                fixture.incident,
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
                "run-9",
                4,
                "d".repeat(64),
                3,
                "7:" + "e".repeat(64));
        Instant issued = NOW.minusSeconds(3600);
        Instant expires = NOW.plusSeconds(3600);
        long trustVersion = 1;
        OpeningFixture.Key technicalSigner = fixture.alice;
        OpeningFixture.Key financialSigner = fixture.bob;
        OpeningFixture.Key stateSigner = fixture.state;
        String technicalNonce = "1".repeat(32);
        String financialNonce = "2".repeat(32);
        String technicalRole = "TECHNICAL";
        String financialRole = "FINANCIAL";
        LiftStatements.Request technicalRequest;
        LiftStatements.Request financialRequest;
        UnaryOperator<LiftVerifier.Proof> proofChange = proof -> proof;
        UnaryOperator<byte[]> authorizationChange = bytes -> bytes;
        Instant verifiedAt = NOW;
        String stateKey = fixture.state.publicKey();

        private ReopeningVerifier.Approval approval(
                LiftStatements.Request stated,
                String role,
                String principal,
                String subject,
                String keyId,
                OpeningFixture.Key signer,
                String nonce) {
            byte[] bytes = LiftStatements.Approval.bytes(
                    stated, role, principal, subject, keyId, 1, trustVersion, nonce, issued, expires);
            return new ReopeningVerifier.Approval(Base64.getEncoder().encodeToString(bytes), signer.sign(bytes));
        }

        LiftVerifier.Proof proof() {
            LiftStatements.Request technicalStated = technicalRequest == null ? request : technicalRequest;
            LiftStatements.Request financialStated = financialRequest == null ? request : financialRequest;
            ReopeningVerifier.Approval technical = approval(
                    technicalStated, technicalRole, "alice", "subject-a", "key-a", technicalSigner, technicalNonce);
            ReopeningVerifier.Approval financial = approval(
                    financialStated, financialRole, "bob", "subject-b", "key-b", financialSigner, financialNonce);
            String technicalDigest = LiftStatements.Approval.parse(
                            Base64.getDecoder().decode(technical.statement()))
                    .digest();
            String financialDigest = LiftStatements.Approval.parse(
                            Base64.getDecoder().decode(financial.statement()))
                    .digest();
            byte[] authorization = LiftStatements.Authorization.bytes(
                    request.environment(),
                    request.deployment(),
                    request.incident(),
                    request.epoch(),
                    request.findingId(),
                    request.digest(),
                    ReopeningVerifier.digestOf(List.of(technicalDigest, financialDigest)),
                    technicalDigest,
                    financialDigest,
                    trustVersion,
                    NOW);
            authorization = authorizationChange.apply(authorization);
            byte[] trust = fixture.trustBytes();
            return proofChange.apply(new LiftVerifier.Proof(
                    Base64.getEncoder().encodeToString(trust),
                    fixture.technicalRoot.publicKey(),
                    fixture.technicalRoot.sign(trust),
                    fixture.financialRoot.publicKey(),
                    fixture.financialRoot.sign(trust),
                    List.of(technical, financial),
                    Base64.getEncoder().encodeToString(authorization),
                    stateSigner.sign(authorization)));
        }

        LiftVerifier.Verified verify() {
            return LiftVerifier.verify(proof(), fixture.policy(), stateKey, verifiedAt);
        }
    }

    private static void assertRefused(Lift lift, String why) {
        assertThatThrownBy(lift::verify).as(why).isInstanceOf(Problem.class);
    }

    @Test
    void anAuthorizedLiftIsAccepted() {
        Lift lift = new Lift();
        LiftVerifier.Verified verified = lift.verify();
        assertThat(verified.request()).isEqualTo(lift.request);
        assertThat(verified.trustVersion()).isEqualTo(1);
    }

    @Test
    void aStatementThatIsNotCanonicalOrIsOfAnotherDispositionIsRefused() {
        Lift lift = new Lift();
        byte[] bytes = lift.request.bytes();
        assertThat(LiftStatements.Request.parse(bytes)).isEqualTo(lift.request);
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        assertThatThrownBy(() -> LiftStatements.Request.parse(
                        text.replace("disposition=ORIGINAL_INTENT_RESOLVED", "disposition=VOIDED")
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(Problem.class);
        assertThatThrownBy(() -> LiftStatements.Request.parse(
                        text.replace("action=LIFT", "action=REOPEN").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(Problem.class);
        assertThatThrownBy(() -> LiftStatements.Request.parse(
                        (text + "extra=1\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(Problem.class);
    }

    @Test
    void anyFieldOfTheRequestThatDiffersBetweenTheApprovalsIsRefused() {
        LiftStatements.Request base = new Lift().request;
        List<UnaryOperator<LiftStatements.Request>> changes = List.of(
                r -> with(r, "environment", "other"),
                r -> with(r, "deployment", "other"),
                r -> with(r, "incident", UUID.randomUUID().toString()),
                r -> with(r, "epoch", "9"),
                r -> with(r, "quarantine-incident", UUID.randomUUID().toString()),
                r -> with(r, "quarantine-epoch", "9"),
                r -> with(r, "finding-id", "finding-2"),
                r -> with(r, "scope", "x.y"),
                r -> with(r, "category", "RESERVATION"),
                r -> with(r, "quarantine-subject", UUID.randomUUID().toString()),
                r -> with(r, "expected-operation", UUID.randomUUID().toString()),
                r -> with(r, "intent-hash", "0".repeat(64)),
                r -> with(r, "quarantine-proposal", "0".repeat(64)),
                r -> with(r, "quarantine-applied-digest", "0".repeat(64)),
                r -> with(r, "basis-run-id", "run-8"),
                r -> with(r, "basis-run-sequence", "5"),
                r -> with(r, "basis-run-digest", "0".repeat(64)),
                r -> with(r, "basis-checkpoint-sequence", "8"),
                r -> with(r, "control-head", "8:" + "0".repeat(64)));
        assertThat(changes).hasSize(LiftStatements.Request.NAMES.size() - 2 + 0);
        for (UnaryOperator<LiftStatements.Request> change : changes) {
            Lift lift = new Lift();
            lift.request = base;
            // The financial approver signed a different lift: both signatures are good, the two do not agree.
            lift.financialRequest = change.apply(base);
            assertThat(lift.financialRequest).isNotEqualTo(base);
            assertRefused(lift, "approvals of different lifts: " + lift.financialRequest);
            // The authorization names the request that was authorized: an approval of another one fails there too.
            Lift both = new Lift();
            both.request = base;
            both.technicalRequest = change.apply(base);
            both.financialRequest = change.apply(base);
            assertRefused(both, "both approvals state another lift than the authorization names");
        }
    }

    private static LiftStatements.Request with(LiftStatements.Request request, String name, String value) {
        List<CanonicalStatement.Field> fields = request.statement(LiftStatements.Request.TYPE).fields().stream()
                .map(field -> field.name().equals(name) ? new CanonicalStatement.Field(name, value) : field)
                .toList();
        return LiftStatements.Request.parse(new CanonicalStatement(LiftStatements.Request.TYPE, fields).bytes());
    }

    @Test
    void theTwoApprovalsMustBeTwoPrincipalsTwoSubjectsAndTwoKeys() {
        Lift samePrincipal = new Lift();
        samePrincipal.fixture.blocks.set(
                1, samePrincipal.fixture.block("alice", "subject-b", "FINANCIAL", "key-b", samePrincipal.fixture.bob));
        assertThatThrownBy(() -> LiftVerifier.verify(
                        proofWith(samePrincipal, "alice", "subject-b"),
                        samePrincipal.fixture.policy(),
                        samePrincipal.stateKey,
                        NOW))
                .isInstanceOf(Problem.class)
                .hasMessageContaining("two principals");

        Lift sameSubject = new Lift();
        sameSubject.fixture.blocks.set(
                1, sameSubject.fixture.block("bob", "SUBJECT-A", "FINANCIAL", "key-b", sameSubject.fixture.bob));
        assertThatThrownBy(() -> LiftVerifier.verify(
                        proofWith(sameSubject, "bob", "SUBJECT-A"),
                        sameSubject.fixture.policy(),
                        sameSubject.stateKey,
                        NOW))
                .isInstanceOf(Problem.class)
                .hasMessageContaining("two principals");

        Lift sameKey = new Lift();
        sameKey.fixture.blocks.set(
                1, sameKey.fixture.block("bob", "subject-b", "FINANCIAL", "key-b", sameKey.fixture.alice));
        sameKey.financialSigner = sameKey.fixture.alice;
        assertRefused(sameKey, "one key for both roles");
    }

    /** A proof whose financial approval names the given principal and subject, which the trust document also lists. */
    private static LiftVerifier.Proof proofWith(Lift lift, String principal, String subject) {
        LiftVerifier.Proof base = lift.proof();
        byte[] financial = LiftStatements.Approval.bytes(
                lift.request,
                "FINANCIAL",
                principal,
                subject,
                "key-b",
                1,
                1,
                lift.financialNonce,
                lift.issued,
                lift.expires);
        ReopeningVerifier.Approval approval = new ReopeningVerifier.Approval(
                Base64.getEncoder().encodeToString(financial), lift.financialSigner.sign(financial));
        byte[] trust = lift.fixture.trustBytes();
        String technicalDigest = LiftStatements.Approval.parse(
                        Base64.getDecoder().decode(base.approvals().get(0).statement()))
                .digest();
        String financialDigest = LiftStatements.Approval.parse(financial).digest();
        byte[] authorization = LiftStatements.Authorization.bytes(
                lift.request.environment(),
                lift.request.deployment(),
                lift.request.incident(),
                lift.request.epoch(),
                lift.request.findingId(),
                lift.request.digest(),
                ReopeningVerifier.digestOf(List.of(technicalDigest, financialDigest)),
                technicalDigest,
                financialDigest,
                1,
                NOW);
        return new LiftVerifier.Proof(
                Base64.getEncoder().encodeToString(trust),
                lift.fixture.technicalRoot.publicKey(),
                lift.fixture.technicalRoot.sign(trust),
                lift.fixture.financialRoot.publicKey(),
                lift.fixture.financialRoot.sign(trust),
                List.of(base.approvals().get(0), approval),
                Base64.getEncoder().encodeToString(authorization),
                lift.stateSigner.sign(authorization));
    }

    @Test
    void oneTechnicalAndOneFinancialApprovalAreRequired() {
        Lift lift = new Lift();
        lift.financialRole = "TECHNICAL";
        assertRefused(lift, "two technical approvals");
        Lift alone = new Lift();
        alone.proofChange = proof -> new LiftVerifier.Proof(
                proof.trustDocument(),
                proof.technicalRootKey(),
                proof.technicalSignature(),
                proof.financialRootKey(),
                proof.financialSignature(),
                proof.approvals().subList(0, 1),
                proof.authorization(),
                proof.authorizationSignature());
        assertRefused(alone, "one approval");
    }

    @Test
    void theNonceOfTheTwoApprovalsDiffers() {
        Lift lift = new Lift();
        lift.financialNonce = lift.technicalNonce;
        assertRefused(lift, "the same nonce twice");
    }

    @Test
    void expiryAndIssueAreJudgedAtTheTimeOfTheLift() {
        Lift late = new Lift();
        late.verifiedAt = NOW.plusSeconds(3600 + 121);
        assertRefused(late, "after the expiry and the skew");
        Lift early = new Lift();
        early.issued = NOW.plusSeconds(600);
        early.expires = NOW.plusSeconds(4200);
        assertRefused(early, "issued in the future");
        Lift long24 = new Lift();
        long24.expires = long24.issued.plusSeconds(24 * 3600 + 1);
        assertRefused(long24, "longer than a day");
        Lift keyEnded = new Lift();
        keyEnded.verifiedAt = Instant.parse("2021-06-01T00:00:00Z");
        keyEnded.issued = keyEnded.verifiedAt.minusSeconds(60);
        keyEnded.expires = keyEnded.verifiedAt.plusSeconds(60);
        assertRefused(keyEnded, "the key was not valid at the time of the lift");
    }

    @Test
    void aWrongSignatureOrAnotherKeyIsRefused() {
        Lift lift = new Lift();
        lift.technicalSigner = lift.fixture.bob;
        assertRefused(lift, "signed with the other authority's key");
        Lift stranger = new Lift();
        stranger.financialSigner = new OpeningFixture.Key();
        assertRefused(stranger, "signed with an unknown key");
    }

    @Test
    void theAuthorizationMustBeSignedWithTheConfiguredStateKeyAndNameTheseApprovals() {
        Lift wrongKey = new Lift();
        wrongKey.stateSigner = new OpeningFixture.Key();
        assertRefused(wrongKey, "authorization signed with another key");
        Lift wrongConfigured = new Lift();
        wrongConfigured.stateKey = new OpeningFixture.Key().publicKey();
        assertRefused(wrongConfigured, "the configured state key is another");
        Lift otherApprovals = new Lift();
        otherApprovals.authorizationChange = bytes -> new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                .replaceAll("approvals=[0-9a-f]{64}", "approvals=" + "0".repeat(64))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertRefused(otherApprovals, "the authorization names other approvals");
        Lift otherIncident = new Lift();
        otherIncident.authorizationChange = bytes -> new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                .replace("incident=" + otherIncident.request.incident(), "incident=" + UUID.randomUUID())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertRefused(otherIncident, "the authorization is for another incident");
    }

    @Test
    void theTrustDocumentMustBeSignedByTheConfiguredRootsAndBeCurrent() {
        Lift lift = new Lift();
        lift.fixture.trustSignerTechnical = new OpeningFixture.Key();
        lift.proofChange = proof -> proof;
        byte[] trust = lift.fixture.trustBytes();
        LiftVerifier.Proof good = lift.proof();
        LiftVerifier.Proof forged = new LiftVerifier.Proof(
                good.trustDocument(),
                good.technicalRootKey(),
                lift.fixture.trustSignerTechnical.sign(trust),
                good.financialRootKey(),
                good.financialSignature(),
                good.approvals(),
                good.authorization(),
                good.authorizationSignature());
        assertThatThrownBy(() -> LiftVerifier.verify(forged, lift.fixture.policy(), lift.stateKey, NOW))
                .isInstanceOf(Problem.class);
        Lift old = new Lift();
        assertThatThrownBy(() -> LiftVerifier.verify(old.proof(), old.fixture.policy(2), old.stateKey, NOW))
                .isInstanceOf(Problem.class);
    }
}
