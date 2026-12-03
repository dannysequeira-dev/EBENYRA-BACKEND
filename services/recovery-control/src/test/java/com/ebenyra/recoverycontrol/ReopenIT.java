package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.AuthorizationFixtures.revocation;
import static com.ebenyra.recoverycontrol.AuthorizationFixtures.second;
import static com.ebenyra.recoverycontrol.TrustFixtures.block;
import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.LeaseStatement;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.ReopeningVerifier;
import com.ebenyra.platform.core.SignedStatements;
import com.ebenyra.recoverycontrol.AuthorizationFixtures.Draft;
import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import com.ebenyra.recoverycontrol.domain.AcceptedRoots;
import com.ebenyra.recoverycontrol.domain.ApprovalPolicy;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Approvals, revocation and reopening over HTTP and their database. */
class ReopenIT {

    private ControlHarness control;
    private RecoveryDriver driver;

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_reopen");
        control.registerTrust();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private Map<String, String> technical() {
        return driver.approval(control.alice).signedBy(control.technicalKey);
    }

    private Map<String, String> financial() {
        return driver.approval(control.bob).signedBy(control.financialKey);
    }

    private List<String> approvals() {
        return control.rows("SELECT concat_ws(' ', principal_id, state, void_reason) FROM approval ORDER BY log_seq");
    }

    private void assertStillAwaiting() {
        assertThat(control.value("SELECT concat(phase, ' ', intake) FROM control_head"))
                .isEqualTo("AWAITING_AUTHORIZATION f");
    }

    private ControlHarness.Answer revoke(Draft draft, Signer signer) {
        return control.post(ControlCluster.REVOCATION_SUBMITTER, "/revocations", draft.signedBy(signer));
    }

    private ControlHarness.Answer revoke(Block key, String reason, Signer signer) {
        return revoke(revocation(key, reason, control.clock.now()), signer);
    }

    /** A person with a key of their own, added to the trust document. */
    private record Person(Block block, Signer key) {}

    private Person person(String principal, AuthorityRole role, String keyId, int version) {
        Signer key = signer();
        return new Person(
                ControlHarness.current(block(principal, "subject-" + principal, role, keyId, version, key)), key);
    }

    @Test
    void authorizedReopeningOpens() {
        driver.toAwaiting();
        Draft first = driver.approval(control.alice);
        Draft second = driver.approval(control.bob);
        assertThat(driver.approve(first.signedBy(control.technicalKey)).ok().text("state"))
                .isEqualTo("PENDING");
        assertStillAwaiting();
        driver.approve(second.signedBy(control.financialKey)).ok();
        // Two approvals alone change nothing: an operator has to ask.
        assertStillAwaiting();

        ControlHarness.Answer reopened = driver.reopen().ok();
        assertThat(reopened.text("phase")).isEqualTo("OPEN");
        assertThat(control.value("SELECT concat(phase, ' ', intake, ' ', epoch) FROM control_head"))
                .isEqualTo("OPEN f 1");
        assertThat(approvals()).containsExactly("alice CONSUMED", "bob CONSUMED");
        assertThat(driver.reopen().ok().body()).isEqualTo(reopened.body());
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'REOPENED'"))
                .isEqualTo("1");
        assertThat(control.value("SELECT reopened_log_seq = (SELECT seq FROM control_log WHERE kind = 'REOPENED')"
                        + " FROM recovery_incident"))
                .isEqualTo("t");

        // A service verifies the opening itself, against roots of its own configuration.
        String challenge = RecoveryDriver.challenge();
        JsonNode body = driver.lease("wallet", challenge, 1, "FENCED", 1).ok().body();
        LeaseStatement lease = LeaseStatement.verified(
                body.get("statement").asString(),
                body.get("signature").asString(),
                new LeaseStatement.Expected(
                        TrustFixtures.ENVIRONMENT,
                        TrustFixtures.DEPLOYMENT,
                        "wallet",
                        challenge,
                        control.statePublicKey(),
                        1,
                        1));
        assertThat(lease.phase()).isEqualTo("OPEN");
        assertThat(lease.authorization()).isEqualTo(ApprovalPolicy.digestOf(List.of(first.digest(), second.digest())));
        JsonNode trust = body.get("reopening").get("trustDocument");
        var verified = new SignedTrustDocument(
                        trust.get("document").asString(),
                        trust.get("technicalRootKey").asString(),
                        trust.get("technicalSignature").asString(),
                        trust.get("financialRootKey").asString(),
                        trust.get("financialSignature").asString())
                .verify(new AcceptedRoots(
                        Set.of(control.technicalRoot.fingerprint()), Set.of(control.financialRoot.fingerprint())));
        List<String> approved = new ArrayList<>();
        for (JsonNode approval : body.get("reopening").get("approvals")) {
            byte[] statement =
                    Base64.getDecoder().decode(approval.get("statement").asString());
            assertThat(verified.document().keys())
                    .anyMatch(key -> SignedStatements.verifies(
                            statement, approval.get("signature").asString(), key.publicKey()));
            approved.add(Digests.sha256Hex(statement));
        }
        assertThat(approved).containsExactlyInAnyOrder(first.digest(), second.digest());

        // The one verification that every service makes accepts what the control plane really sends.
        List<ReopeningVerifier.Approval> given = new ArrayList<>();
        for (JsonNode approval : body.get("reopening").get("approvals")) {
            given.add(new ReopeningVerifier.Approval(
                    approval.get("statement").asString(),
                    approval.get("signature").asString()));
        }
        ReopeningVerifier.Proof proof = new ReopeningVerifier.Proof(
                trust.get("document").asString(),
                trust.get("technicalRootKey").asString(),
                trust.get("technicalSignature").asString(),
                trust.get("financialRootKey").asString(),
                trust.get("financialSignature").asString(),
                given);
        ReopeningVerifier.Policy policy = new ReopeningVerifier.Policy(
                TrustFixtures.ENVIRONMENT,
                TrustFixtures.DEPLOYMENT,
                Set.of(control.technicalRoot.fingerprint()),
                Set.of(control.financialRoot.fingerprint()),
                1);
        ReopeningVerifier.verify(lease, proof, policy);
        assertThat(lease.reopenedLogSequence())
                .isEqualTo(Long.parseLong(control.value("SELECT seq FROM control_log WHERE kind = 'REOPENED'")));
        assertThat(lease.reopenedAt()).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]{8}Z");
        // A service that requires a newer trust document refuses this one.
        ReopeningVerifier.Policy newer = new ReopeningVerifier.Policy(
                policy.environment(), policy.deployment(), policy.technicalRoots(), policy.financialRoots(), 2);
        assertThatThrownBy(() -> ReopeningVerifier.verify(lease, proof, newer)).isInstanceOf(Problem.class);
    }

    @Test
    void afterAnAuthorizedReopeningABackupRegistersAndOnlyAnIncidentAdvancesTheEpoch() {
        driver.toOpen();
        var set = ManifestFixtures.manifest(1, 10);
        control.post(
                        ControlCluster.BACKUP_REGISTRAR,
                        "/checkpoints/registrations",
                        Map.of("manifest", ManifestFixtures.encoded(set.canonical())))
                .ok();
        control.post(
                        ControlCluster.BACKUP_VERIFIER,
                        "/checkpoints/registrations/" + set.digest() + "/verification",
                        Map.of("verificationReportDigest", set.verificationReportDigest(), "outcome", "VERIFIED"))
                .ok();
        assertThat(control.value("SELECT concat(epoch, ' ', latest_checkpoint_seq) FROM control_head"))
                .isEqualTo("1 1");

        RecoveryDriver next = new RecoveryDriver(control);
        next.toReconciling(1, "wallet");
        next.reconciliation(next.evidence().run("scope-a", "run-9", 1, "PASSED"))
                .ok();
        next.advance("AWAITING_AUTHORIZATION").ok();
        assertThat(next.binding().ok().text("checkpointDigest")).isEqualTo(set.digest());
        next.approveBoth();
        next.reopen().ok();
        assertThat(control.value("SELECT concat(phase, ' ', epoch, ' ', latest_checkpoint_seq) FROM control_head"))
                .isEqualTo("OPEN 2 1");
    }

    @Test
    void approvalsAreTakenInOnlyWhileAuthorizationIsAwaited() {
        driver.toAwaiting();
        Draft late = driver.approval(control.alice);
        driver.approveBoth();
        driver.reopen().ok();

        driver.approve(late.signedBy(control.technicalKey)).refused(409, "RECOVERY_PHASE_BLOCKED");

        assertThat(approvals()).containsExactly("alice CONSUMED", "bob CONSUMED");
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'APPROVAL_REFUSED'"
                        + " AND convert_from(body, 'UTF8') LIKE '%code=RECOVERY_PHASE_BLOCKED%'"))
                .isEqualTo("1");
    }

    @Test
    void theHeadDoesNotOpenOnApprovalsConsumedByAnotherTransaction() {
        driver.toAwaiting();
        driver.approveBoth();
        control.execute("control_app", "UPDATE approval SET state = 'CONSUMED' WHERE state = 'PENDING'");

        assertThatThrownBy(() -> control.moveHead("phase = 'OPEN'"))
                .hasMessageContaining("opens only by consuming one approval of each role");
        assertStillAwaiting();
    }

    @Test
    void invalidSignatureRefused() {
        driver.toAwaiting();
        Draft draft = driver.approval(control.alice);
        String other = control.technicalKey.sign(
                draft.with("nonce", AuthorizationFixtures.nonce()).bytes());

        for (Map<String, String> bad : List.of(
                draft.signedBy(control.financialKey),
                draft.signedBy(signer()),
                draft.signedBy(control.technicalRoot),
                draft.signed(other),
                draft.signed("AAAA"),
                draft.signed("not base64"))) {
            driver.approve(bad).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        }
        Map<String, String> tampered = Map.of(
                "statement",
                ControlHarness.base64(
                        draft.with("expires-at", second(control.clock.now().plusSeconds(7200)))
                                .bytes()),
                "signature",
                control.technicalKey.sign(draft.bytes()));
        driver.approve(tampered).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(Map.of("statement", ControlHarness.base64("approve".getBytes()), "signature", other))
                .refused(400, "MALFORMED_STATEMENT");
        assertThat(approvals()).isEmpty();
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertStillAwaiting();
    }

    @Test
    void samePrincipalBothRolesRefused() {
        driver.toAwaiting();
        driver.approve(technical()).ok();

        Draft alice = driver.approval(control.alice);
        // Her own key under the other role, and the other key under her name.
        driver.approve(alice.with("role", "FINANCIAL").signedBy(control.technicalKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        Draft bobAsAlice =
                driver.approval(control.bob).with("principal", "alice").with("subject", "subject-a");
        driver.approve(bobAsAlice.signedBy(control.financialKey)).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(driver.approval(control.bob).with("subject", "subject-a").signedBy(control.financialKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        // Nor can one be given both by a trust document.
        control.succeedTrust(List.of(
                        control.alice,
                        ControlHarness.current(
                                block("alice", "subject-a", AuthorityRole.FINANCIAL, "key-z", 1, signer())),
                        control.bob))
                .refused(400, "INVALID_TRUST_DOCUMENT");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertStillAwaiting();
    }

    @Test
    void twoKeysOfOneRoleRefused() {
        Person carol = person("carol", AuthorityRole.TECHNICAL, "key-c", 1);
        control.succeedTrust(List.of(control.alice, control.bob, carol.block())).ok();
        driver.toAwaiting();
        driver.approve(technical()).ok();

        driver.approve(driver.approval(carol.block()).signedBy(carol.key())).refused(409, "APPROVAL_ALREADY_PENDING");
        driver.approve(technical()).refused(409, "APPROVAL_ALREADY_PENDING");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertThat(approvals()).containsExactly("alice PENDING");
        assertStillAwaiting();
    }

    @Test
    void revokedKeyRefused() {
        driver.toAwaiting();
        revoke(control.alice, "PERSONNEL", control.technicalRoot).ok();

        driver.approve(technical()).refused(403, "KEY_REVOKED");
        driver.approve(financial()).ok();
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        // A later trust document that still lists the key does not restore it.
        control.succeedTrust(List.of(control.alice, control.bob)).ok();
        driver.approve(technical()).refused(403, "KEY_REVOKED");
        assertStillAwaiting();
    }

    @Test
    void revocationVoidsPendingApprovals() {
        driver.toAwaiting();
        driver.approveBoth();

        ControlHarness.Answer revoked =
                revoke(control.alice, "ROTATED", control.technicalKey).ok();

        assertThat(revoked.number("voidedApprovals")).isEqualTo(1);
        assertThat(revoked.body().get("initiatedIncident").isNull()).isTrue();
        assertThat(approvals()).containsExactly("alice VOID KEY_REVOKED", "bob PENDING");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertStillAwaiting();
    }

    @Test
    void compromiseVoidsCounterpart() {
        driver.toAwaiting();
        driver.approveBoth();

        ControlHarness.Answer revoked =
                revoke(control.alice, "COMPROMISED", control.financialRoot).ok();

        assertThat(revoked.number("voidedApprovals")).isEqualTo(2);
        assertThat(approvals()).containsExactly("alice VOID KEY_REVOKED", "bob VOID COUNTERPART_OF_COMPROMISED_KEY");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        // Nothing was opened with the key, so no new incident starts.
        assertThat(control.value("SELECT epoch FROM control_head")).isEqualTo("1");
        assertStillAwaiting();
    }

    @Test
    void onlyARootOrTheKeyItselfRevokesAndEachRevocationCountsOnce() {
        Draft draft = revocation(control.alice, "ROTATED", control.clock.now());
        for (Signer foreign : List.of(control.financialKey, signer())) {
            revoke(draft, foreign).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        }
        revoke(draft.with("deployment", "elsewhere"), control.technicalRoot).refused(400, "INVALID_REVOCATION");
        revoke(draft.with("reason", "BORED"), control.technicalRoot).refused(400, "INVALID_REVOCATION");
        revoke(draft.with("key-id", "key-x"), control.technicalRoot).refused(404, "NOT_FOUND");
        control.post(ControlCluster.APPROVAL_SUBMITTER, "/revocations", draft.signedBy(control.technicalRoot))
                .refused(403, "FORBIDDEN");
        assertThat(control.value("SELECT count(*) FROM key_revocation")).isEqualTo("0");
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'REVOCATION_REFUSED'"))
                .isEqualTo("5");

        revoke(draft, control.technicalRoot).ok();
        revoke(draft, control.technicalRoot).ok();
        revoke(control.alice, "ROTATED", control.financialRoot).ok();
        assertThat(control.value("SELECT count(*) FROM control_log WHERE kind = 'KEY_REVOKED'"))
                .isEqualTo("1");
        revoke(
                        revocation(control.bob, "ROTATED", control.clock.now()).with("nonce", draft.get("nonce")),
                        control.technicalRoot)
                .refused(409, "APPROVAL_REPLAYED");
        // The same key can still be reported compromised later.
        revoke(control.alice, "COMPROMISED", control.technicalRoot).ok();
        assertThat(control.rows("SELECT reason FROM key_revocation ORDER BY log_seq"))
                .containsExactly("ROTATED", "COMPROMISED");
    }

    @Test
    void aCompromisedKeyThatTookPartInTheReopeningStartsANewIncident() {
        driver.toOpen();
        assertThat(revoke(control.bob, "ROTATED", control.financialRoot)
                        .ok()
                        .body()
                        .get("initiatedIncident")
                        .isNull())
                .isTrue();
        assertThat(control.value("SELECT concat(phase, ' ', epoch) FROM control_head"))
                .isEqualTo("OPEN 1");

        String incident =
                revoke(control.alice, "COMPROMISED", control.technicalRoot).ok().text("initiatedIncident");

        assertThat(control.value("SELECT concat(phase, ' ', epoch, ' ', intake, ' ', incident_id) FROM control_head"))
                .isEqualTo("FENCING 2 f " + incident);
        // What the reopening consumed stays as it was.
        assertThat(approvals()).containsExactly("alice CONSUMED", "bob CONSUMED");
    }

    @Test
    void expiredApprovalRefused() {
        driver.toAwaiting();
        Instant now = control.clock.now();
        Draft draft = driver.approval(control.alice).with("issued-at", second(now.minusSeconds(3600)));

        driver.approve(draft.with("expires-at", second(now.minusSeconds(130))).signedBy(control.technicalKey))
                .refused(403, "APPROVAL_EXPIRED");
        for (Draft impossible : List.of(
                draft.with("expires-at", draft.get("issued-at")),
                draft.with("expires-at", second(now.minusSeconds(3600).plus(Duration.ofHours(25)))),
                driver.approval(control.alice).with("issued-at", second(now.plusSeconds(300))))) {
            driver.approve(impossible.signedBy(control.technicalKey)).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        }
        assertThat(approvals()).isEmpty();

        // Good when submitted, expired when reopening is asked for.
        driver.approve(draft.with("expires-at", second(now.plusSeconds(60))).signedBy(control.technicalKey))
                .ok();
        driver.approve(financial()).ok();
        control.clock.advance(Duration.ofSeconds(200));
        driver.reopen().refused(403, "APPROVAL_EXPIRED");
        assertStillAwaiting();
        // A fresh one takes the place of the expired one.
        driver.approve(technical()).ok();
        assertThat(approvals()).containsExactly("alice VOID NO_LONGER_VALID", "bob PENDING", "alice PENDING");
        driver.reopen().ok();
    }

    @Test
    void notYetValidKeyRefused() {
        Person later = person("carol", AuthorityRole.TECHNICAL, "key-c", 1);
        Instant now = Instant.now();
        Block future = later.block()
                .withValidity(second(now.plus(Duration.ofHours(1))), second(now.plus(Duration.ofDays(30))));
        Person gone = person("dave", AuthorityRole.TECHNICAL, "key-d", 1);
        Block past = gone.block()
                .withValidity(second(now.minus(Duration.ofDays(30))), second(now.minus(Duration.ofMinutes(1))));
        control.succeedTrust(List.of(control.alice, control.bob, future, past)).ok();
        driver.toAwaiting();

        driver.approve(driver.approval(future).signedBy(later.key())).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(driver.approval(past).signedBy(gone.key())).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertThat(approvals()).isEmpty();
        assertStillAwaiting();
    }

    @Test
    void replayedNonceRefused() {
        driver.toAwaiting();
        Draft first = driver.approval(control.alice);
        driver.approve(first.signedBy(control.technicalKey)).ok();

        driver.approve(first.signedBy(control.technicalKey)).refused(409, "APPROVAL_REPLAYED");
        driver.approve(driver.approval(control.bob)
                        .with("nonce", first.get("nonce"))
                        .signedBy(control.financialKey))
                .refused(409, "APPROVAL_REPLAYED");
        driver.approve(financial()).ok();
        driver.reopen().ok();

        RecoveryDriver next = new RecoveryDriver(control);
        next.toAwaiting();
        next.approve(first.signedBy(control.technicalKey)).refused(409, "APPROVAL_REPLAYED");
        next.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
    }

    @Test
    void approvalFromPreviousEpochRefused() {
        driver.toAwaiting();
        Draft held = driver.approval(control.alice);
        driver.approve(financial()).ok();

        RecoveryDriver next = new RecoveryDriver(control);
        next.toAwaiting();

        assertThat(approvals()).containsExactly("bob VOID SUPERSEDED_BY_INCIDENT");
        next.approve(held.signedBy(control.technicalKey)).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(held.signedBy(control.technicalKey)).refused(409, "INCIDENT_SUPERSEDED");
        driver.reopen().refused(409, "INCIDENT_SUPERSEDED");
        // Naming the new incident but the earlier epoch, or the other way round.
        Draft current = next.approval(control.alice);
        next.approve(current.with("epoch", "1").signedBy(control.technicalKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        next.approve(current.with("incident", driver.incident.toString()).signedBy(control.technicalKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        next.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
    }

    private void assertBindingRefused(String field, String value) {
        driver.approve(driver.approval(control.alice).with(field, value).signedBy(control.technicalKey))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
    }

    @Test
    void wrongEvidenceDigestRefused() {
        driver.toAwaiting();

        assertBindingRefused("evidence-digest", Digests.sha256Hex("other evidence"));
        assertBindingRefused("checkpoint-sequence", "1");
        assertBindingRefused("checkpoint-digest", Digests.sha256Hex("another checkpoint"));
        assertBindingRefused("trust-version", "2");
        assertBindingRefused("action", "REANCHOR");
        assertBindingRefused("action", "ADMIT_LEGACY_CHECKPOINT");
        assertBindingRefused("key-version", "2");

        assertThat(approvals()).isEmpty();
        assertStillAwaiting();
    }

    @Test
    void wrongEnvironmentRefused() {
        driver.toAwaiting();

        assertBindingRefused("environment", "production");
        assertBindingRefused("deployment", "elsewhere");

        assertThat(approvals()).isEmpty();
        assertStillAwaiting();
    }

    @Test
    void staleControlHeadRefused() {
        driver.toAwaiting();
        Draft before = driver.approval(control.alice);
        // The newest log entry is not the one that was frozen.
        assertBindingRefused(
                "control-head",
                control.value("SELECT concat(seq, ':', entry_digest) FROM control_log ORDER BY seq DESC LIMIT 1"));

        // The same evidence frozen again has another head, and so another digest.
        driver.reconciliation(driver.evidence().run("scope-b", "run-2", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.approve(before.signedBy(control.technicalKey)).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertBindingRefused("control-head", before.get("control-head"));
        assertThat(approvals()).isEmpty();
    }

    @Test
    void missingEvidenceCannotBeOverriddenByTwoApprovals() {
        driver.toAwaiting();
        // What both authorities would sign if they ignored that evidence is missing.
        Draft technical = driver.approval(control.alice);
        Draft financial = driver.approval(control.bob);
        RecoveryDriver next = new RecoveryDriver(control);
        next.toReconciling(0);
        next.reconciliation(next.evidence().run("scope-a", "run-1", 0, "DISCREPANCIES", "finding-1"))
                .ok();
        next.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");

        for (Draft draft : List.of(technical, financial)) {
            Signer key = draft == technical ? control.technicalKey : control.financialKey;
            next.approve(draft.with("incident", next.incident.toString())
                            .with("epoch", "2")
                            .signedBy(key))
                    .refused(409, "EVIDENCE_INCOMPLETE");
        }
        next.reopen().refused(409, "EVIDENCE_INCOMPLETE");
        assertThat(approvals()).isEmpty();
        assertThat(control.value("SELECT concat(phase, ' ', intake) FROM control_head"))
                .isEqualTo("RECONCILING f");
    }

    @Test
    void newEvidenceVoidsApprovals() {
        driver.toAwaiting();
        driver.approveBoth();

        driver.reconciliation(driver.evidence().run("scope-a", "run-2", 0, "FAILED"))
                .ok();

        assertThat(approvals()).containsExactly("alice VOID EVIDENCE_CHANGED", "bob VOID EVIDENCE_CHANGED");
        driver.reopen().refused(409, "EVIDENCE_INCOMPLETE");
        // The failed validation also blocks a new freeze until a later run passes.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "EVIDENCE_INCOMPLETE");
        driver.reconciliation(driver.evidence().run("scope-a", "run-3", 0, "PASSED"))
                .ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
    }

    @Test
    void rotatingTrustVoidsPendingApprovalsAndRetiresTheOldKey() {
        driver.toAwaiting();
        driver.approveBoth();
        Person rotated = person("alice", AuthorityRole.TECHNICAL, "key-a", 2);
        Block next =
                ControlHarness.current(block("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", 2, rotated.key()));

        control.succeedTrust(List.of(next, control.bob)).ok();

        assertThat(approvals()).containsExactly("alice VOID TRUST_CHANGED", "bob VOID TRUST_CHANGED");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(technical()).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.approve(driver.approval(next).signedBy(rotated.key())).ok();
        driver.approve(financial()).ok();
        driver.reopen().ok();
    }

    @Test
    void nothingReopensByItselfAlsoWhileSigningIsUnavailable() throws Exception {
        control.restart(new ControlHarness.Options(true, true, List.of()));
        driver.toAwaiting();
        driver.approveBoth();
        TimeUnit.MILLISECONDS.sleep(2500);
        assertStillAwaiting();

        // Without the state key no service gets a lease, and the phase stays as it is.
        control.restart(new ControlHarness.Options(false, true, List.of()));
        TimeUnit.MILLISECONDS.sleep(2500);
        driver.lease("wallet", RecoveryDriver.challenge(), 1, "FENCED", 1).refused(503, "RECOVERY_FENCE_UNAVAILABLE");
        assertStillAwaiting();
        assertThat(approvals()).containsExactly("alice PENDING", "bob PENDING");
    }

    @Test
    void everyRefusedSubmissionIsRecordedWithoutWhatWasSubmitted() {
        driver.toAwaiting();
        Draft wrong = driver.approval(control.alice).with("deployment", "elsewhere");
        driver.approve(wrong.signedBy(control.technicalKey)).refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        driver.reopen().refused(403, "RECOVERY_AUTHORIZATION_INVALID");

        assertThat(control.rows("SELECT concat(kind, ' ', actor, ' ', convert_from(body, 'UTF8')) FROM control_log"
                        + " WHERE kind LIKE '%REFUSED' ORDER BY seq"))
                .containsExactly(
                        "APPROVAL_REFUSED approval-submitter ebenyra-recovery-log-refusal/1\ntarget="
                                + driver.incident + "\nsubmission=" + wrong.digest()
                                + "\ncode=RECOVERY_AUTHORIZATION_INVALID\n",
                        "REOPEN_REFUSED recovery-operator ebenyra-recovery-log-refusal/1\ntarget=" + driver.incident
                                + "\nsubmission=-\ncode=RECOVERY_AUTHORIZATION_INVALID\n");
    }
}
