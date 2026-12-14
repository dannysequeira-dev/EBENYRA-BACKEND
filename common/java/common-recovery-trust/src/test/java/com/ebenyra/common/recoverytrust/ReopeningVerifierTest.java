package com.ebenyra.common.recoverytrust;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Each refusal of the one verification that a service makes before it accepts an opening. */
class ReopeningVerifierTest {

    private static final String CHALLENGE = "a".repeat(32);

    private static void assertAccepted(OpeningFixture fixture) {
        ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), fixture.policy());
    }

    private static void assertRefused(OpeningFixture fixture, String why) {
        assertThatThrownBy(
                        () -> ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), fixture.policy()))
                .as(why)
                .isInstanceOf(Problem.class);
    }

    private static void assertRefused(OpeningFixture fixture, Consumer<OpeningFixture> change, String why) {
        change.accept(fixture);
        assertRefused(fixture, why);
    }

    private static void assertRefusedWithCode(OpeningFixture fixture, String code) {
        assertThatThrownBy(
                        () -> ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), fixture.policy()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void anAuthorizedOpeningIsAccepted() {
        assertAccepted(new OpeningFixture());
    }

    @Test
    void expiryIsJudgedAtTheReopeningTimeNotAtTheTimeOfTheLease() {
        // The approvals ended in 2020. A verifier that read the clock would refuse them now.
        OpeningFixture fixture = new OpeningFixture();
        assertAccepted(fixture);
        // The same approvals are refused if the signed reopening lies beyond their expiry and skew.
        fixture.reopenedAt = fixture.reopenedAt.plusSeconds(3600 + 121);
        assertRefused(fixture, "reopened after the approvals expired");
    }

    @Test
    void anApprovalIssuedAfterTheReopeningIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        fixture.technical.put("issued-at", fixture.reopenedAt.plusSeconds(600).toString());
        fixture.technical.put("expires-at", fixture.reopenedAt.plusSeconds(4200).toString());
        assertRefused(fixture, "issued after the reopening");
    }

    @Test
    void anApprovalLongerThanADayIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        fixture.financial.put(
                "issued-at", fixture.reopenedAt.minusSeconds(86_400).toString());
        fixture.financial.put("expires-at", fixture.reopenedAt.plusSeconds(10).toString());
        assertRefused(fixture, "valid for more than 24 hours");
    }

    @Test
    void aKeyThatWasNotValidAtTheReopeningIsRefused() {
        OpeningFixture early = new OpeningFixture();
        early.blocks.get(0).put("not-before", "2020-06-01T12:00:01Z");
        assertRefused(early, "not yet valid");
        OpeningFixture late = new OpeningFixture();
        late.blocks.get(1).put("not-after", "2020-06-01T11:59:59Z");
        assertRefused(late, "no longer valid");
    }

    @Test
    void anOpenStateWithoutItsProofIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        assertThatThrownBy(() -> ReopeningVerifier.verify(fixture.openLease(CHALLENGE), null, fixture.policy()))
                .isInstanceOf(Problem.class);
        fixture.authorizationOverride = "-";
        assertRefused(fixture, "no authorization is named");
    }

    @Test
    void aStateWithoutAReopeningTimeIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        LeaseStatement lease = fixture.openLease(CHALLENGE);
        LeaseStatement withoutTime = new LeaseStatement(
                lease.environment(),
                lease.deployment(),
                lease.service(),
                lease.challenge(),
                lease.issuedAt(),
                lease.leaseTtlMillis(),
                lease.epoch(),
                lease.phase(),
                lease.intake(),
                lease.incident(),
                lease.checkpointSequence(),
                lease.controlHead(),
                lease.trustVersion(),
                lease.authorization(),
                "-",
                0,
                lease.watermarkEpoch(),
                lease.watermarkFloor());
        assertThatThrownBy(() -> ReopeningVerifier.verify(withoutTime, fixture.proof(), fixture.policy()))
                .isInstanceOf(Problem.class);
    }

    @Test
    void epochZeroIsNeverOpenedByAnAuthorization() {
        OpeningFixture fixture = new OpeningFixture();
        fixture.epoch = 0;
        assertRefused(fixture, "epoch 0");
    }

    @Test
    void aProofWhoseDigestDiffersFromTheSignedAuthorizationIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        fixture.authorizationOverride = "f".repeat(64);
        assertRefusedWithCode(fixture, "RECOVERY_AUTHORIZATION_INVALID");
    }

    @Test
    void approvalsOfAnotherEpochIncidentEnvironmentDeploymentActionOrTrustVersionAreRefused() {
        assertRefused(new OpeningFixture(), f -> f.technical.put("epoch", "2"), "epoch");
        assertRefused(
                new OpeningFixture(),
                f -> f.financial.put("incident", java.util.UUID.randomUUID().toString()),
                "incident");
        assertRefused(new OpeningFixture(), f -> f.technical.put("environment", "production"), "environment");
        assertRefused(new OpeningFixture(), f -> f.financial.put("deployment", "elsewhere"), "deployment");
        assertRefused(new OpeningFixture(), f -> f.financial.put("action", "REANCHOR"), "action");
        assertRefused(new OpeningFixture(), f -> f.technical.put("trust-version", "2"), "trust version");
        assertRefused(new OpeningFixture(), f -> f.technical.put("checkpoint-sequence", "3"), "checkpoint");
    }

    @Test
    void theTwoApprovalsMustBeTwoPrincipalsTwoSubjectsAndTwoKeys() {
        // One principal holds both roles.
        OpeningFixture principal = new OpeningFixture();
        principal.blocks.set(1, principal.block("alice", "subject-a", "FINANCIAL", "key-b", principal.bob));
        principal.financial.put("principal", "alice");
        principal.financial.put("subject", "subject-a");
        assertRefused(principal, "one principal");

        // Two principals whose subjects differ only in case.
        OpeningFixture subject = new OpeningFixture();
        subject.blocks.set(1, subject.block("bob", "Subject-A", "FINANCIAL", "key-b", subject.bob));
        subject.financial.put("subject", "Subject-A");
        assertRefused(subject, "one subject");

        // One key listed under two identifiers.
        OpeningFixture key = new OpeningFixture();
        key.blocks.set(1, key.block("bob", "subject-b", "FINANCIAL", "key-b", key.alice));
        key.financialSigner = key.alice;
        assertRefused(key, "one key");
    }

    @Test
    void oneTechnicalAndOneFinancialApprovalAreRequired() {
        OpeningFixture bothTechnical = new OpeningFixture();
        bothTechnical.blocks.set(1, bothTechnical.block("bob", "subject-b", "TECHNICAL", "key-b", bothTechnical.bob));
        bothTechnical.financial.put("role", "TECHNICAL");
        assertRefused(bothTechnical, "two technical approvals");

        OpeningFixture fixture = new OpeningFixture();
        assertThatThrownBy(() -> ReopeningVerifier.verify(
                        fixture.openLease(CHALLENGE),
                        fixture.proof(List.of(fixture.technicalApproval())),
                        fixture.policy()))
                .isInstanceOf(Problem.class);
        assertThatThrownBy(() -> ReopeningVerifier.verify(
                        fixture.openLease(CHALLENGE),
                        fixture.proof(List.of(
                                fixture.technicalApproval(), fixture.financialApproval(), fixture.financialApproval())),
                        fixture.policy()))
                .isInstanceOf(Problem.class);
    }

    @Test
    void aWrongOrMissingSignatureIsRefused() {
        assertRefused(new OpeningFixture(), f -> f.financialSigner = f.alice, "signed by another key");
        OpeningFixture unknown = new OpeningFixture();
        unknown.financial.put("key-id", "key-z");
        assertRefused(unknown, "a key that the document does not list");
        OpeningFixture mismatched = new OpeningFixture();
        mismatched.technical.put("principal", "mallory");
        assertRefused(mismatched, "another principal than the key's");
        OpeningFixture role = new OpeningFixture();
        role.blocks.get(0).put("role", "FINANCIAL");
        assertRefused(role, "another role than the key's");
    }

    @Test
    void aTamperedApprovalIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        ReopeningVerifier.Approval technical = fixture.technicalApproval();
        String text = new String(Base64.getDecoder().decode(technical.statement()), StandardCharsets.UTF_8)
                .replace("epoch=1", "epoch=9");
        ReopeningVerifier.Approval changed = new ReopeningVerifier.Approval(
                Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)), technical.signature());
        assertThatThrownBy(() -> ReopeningVerifier.verify(
                        fixture.openLease(CHALLENGE),
                        fixture.proof(List.of(changed, fixture.financialApproval())),
                        fixture.policy()))
                .isInstanceOf(Problem.class);
        String nonCanonical = text.replace("epoch=9\n", "epoch=9 \n");
        assertThatThrownBy(() -> ReopeningVerifier.verify(
                        fixture.openLease(CHALLENGE),
                        fixture.proof(List.of(
                                new ReopeningVerifier.Approval(
                                        Base64.getEncoder()
                                                .encodeToString(nonCanonical.getBytes(StandardCharsets.UTF_8)),
                                        technical.signature()),
                                fixture.financialApproval())),
                        fixture.policy()))
                .isInstanceOf(Problem.class);
    }

    @Test
    void theTwoApprovalsMustCoverTheSameEvidence() {
        OpeningFixture fixture = new OpeningFixture();
        fixture.financial.put("evidence-digest", "e".repeat(64));
        assertRefused(fixture, "different evidence");
        OpeningFixture head = new OpeningFixture();
        head.financial.put("control-head", "10:" + "c".repeat(64));
        assertRefused(head, "different control log head");
    }

    @Test
    void theTrustDocumentMustBeSignedByBothConfiguredRoots() {
        OpeningFixture other = new OpeningFixture();
        OpeningFixture fixture = new OpeningFixture();
        // Roots that this service does not know.
        assertThatThrownBy(
                        () -> ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), other.policy()))
                .isInstanceOf(Problem.class);
        // One root signing for both.
        assertRefused(new OpeningFixture(), f -> f.trustSignerFinancial = f.technicalRoot, "one root twice");
        assertRefused(new OpeningFixture(), f -> f.trustSignerTechnical = f.alice, "an authority key as a root");
    }

    @Test
    void aTrustDocumentOlderThanTheConfiguredMinimumIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        assertThatThrownBy(() ->
                        ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), fixture.policy(2)))
                .isInstanceOf(Problem.class);
        fixture.trustVersion = 2;
        fixture.technical.put("trust-version", "2");
        fixture.financial.put("trust-version", "2");
        ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), fixture.policy(2));
    }

    @Test
    void aTrustDocumentOfAnotherDeploymentIsRefused() {
        OpeningFixture fixture = new OpeningFixture();
        ReopeningVerifier.Policy elsewhere = new ReopeningVerifier.Policy(
                OpeningFixture.ENVIRONMENT,
                "elsewhere",
                java.util.Set.of(fixture.technicalRoot.fingerprint()),
                java.util.Set.of(fixture.financialRoot.fingerprint()),
                1);
        assertThatThrownBy(() -> ReopeningVerifier.verify(fixture.openLease(CHALLENGE), fixture.proof(), elsewhere))
                .isInstanceOf(Problem.class);
    }

    @Test
    void aRootKeyCannotBeAnAuthorityKey() {
        OpeningFixture configured = new OpeningFixture();
        configured.blocks.set(1, configured.block("bob", "subject-b", "FINANCIAL", "key-b", configured.financialRoot));
        configured.financialSigner = configured.financialRoot;
        assertRefused(configured, "a configured root as an authority");

        OpeningFixture announced = new OpeningFixture();
        announced.nextRoots = Optional.of(List.of(announced.alice.fingerprint(), announced.bob.fingerprint()));
        assertRefused(announced, "an announced root as an authority");
    }

    @Test
    void aPolicyNeedsDisjointRootsAndAMinimumVersion() {
        OpeningFixture fixture = new OpeningFixture();
        String root = fixture.technicalRoot.fingerprint();
        assertThatThrownBy(() ->
                        new ReopeningVerifier.Policy("sandbox", "d", java.util.Set.of(), java.util.Set.of(root), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        new ReopeningVerifier.Policy("sandbox", "d", java.util.Set.of(root), java.util.Set.of(root), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReopeningVerifier.Policy(
                        "sandbox",
                        "d",
                        java.util.Set.of(root),
                        java.util.Set.of(fixture.financialRoot.fingerprint()),
                        0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
