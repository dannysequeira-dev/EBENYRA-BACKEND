package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The governed lift of a quarantine (ADR-021) on the control plane, over HTTP and its database: the request that the
 * control plane builds from kept evidence, the two approvals, the authorization, the statement that Transactions
 * applied it, and what each refusal looks like.
 */
class QuarantineLiftIT {

    private static final String SCOPE = EvidenceFixtures.SCOPE_A;
    private static final String FINDING = "finding-1";

    private ControlHarness control;
    private RecoveryDriver driver;
    private final UUID operation = UUID.fromString(EvidenceFixtures.operationOf(FINDING));

    @BeforeEach
    void start() {
        control = new ControlHarness("db_it_lift");
        control.registerTrust();
        driver = new RecoveryDriver(control);
    }

    @AfterEach
    void stop() {
        control.close();
    }

    private byte[] quarantine(String finding) {
        return driver.evidence().operationQuarantine(finding);
    }

    private static String proposal(UUID subject) {
        return EvidenceFixtures.operationProposalOf(FINDING);
    }

    private byte[] applied(String finding) {
        return driver.evidence().operationApplied(finding);
    }

    /** An incident that found, quarantined and applied a quarantine, and then ran the scope again. */
    private void reconcilingWithAQuarantine() {
        driver.toReconciling(0);
        driver.run(SCOPE, "run-1", 0, "DISCREPANCIES", FINDING + "#").ok();
        driver.transactions(quarantine(FINDING)).ok();
        driver.transactions(applied(FINDING)).ok();
    }

    private void laterPassedRun(String runId) {
        driver.run(SCOPE, runId, 0, "PASSED").ok();
    }

    private String liftPath(String suffix) {
        return "/incidents/" + driver.incident + "/lifts/" + FINDING + suffix;
    }

    private ControlHarness.Answer requestLift() {
        return control.post(ControlCluster.RECOVERY_OPERATOR, liftPath(""), Map.of());
    }

    private ControlHarness.Answer binding() {
        return control.get(ControlCluster.RECOVERY_OPERATOR, liftPath("/binding"));
    }

    private ControlHarness.Answer authorize() {
        return control.post(ControlCluster.RECOVERY_OPERATOR, liftPath("/authorize"), Map.of());
    }

    private LiftStatements.Request requestOf(ControlHarness.Answer answer) {
        return LiftStatements.Request.parse(answer.text("request").getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, String> signed(LiftStatements.Request request, Block authority, Signer signer, String nonce) {
        Instant now = control.clock.now();
        byte[] bytes = LiftStatements.Approval.bytes(
                request,
                authority.role(),
                authority.principal(),
                authority.subject(),
                authority.keyId(),
                Long.parseLong(authority.keyVersion()),
                1,
                nonce,
                Instant.parse(AuthorizationFixtures.second(now)),
                Instant.parse(AuthorizationFixtures.second(now.plusSeconds(3600))));
        return Map.of("statement", ControlHarness.base64(bytes), "signature", signer.sign(bytes));
    }

    private ControlHarness.Answer approve(Map<String, String> signed) {
        return control.post(ControlCluster.APPROVAL_SUBMITTER, liftPath("/approvals"), signed);
    }

    private ControlHarness.Answer approveTechnical(LiftStatements.Request request) {
        return approve(signed(request, control.alice, control.technicalKey, AuthorizationFixtures.nonce()));
    }

    private ControlHarness.Answer approveFinancial(LiftStatements.Request request) {
        return approve(signed(request, control.bob, control.financialKey, AuthorizationFixtures.nonce()));
    }

    /** What Transactions verifies, as the control plane returned it. */
    private LiftVerifier.Proof proofOf(JsonNode body) {
        List<ReopeningVerifier.Approval> approvals = new ArrayList<>();
        body.get("approvals")
                .forEach(node -> approvals.add(new ReopeningVerifier.Approval(
                        node.get("statement").asString(), node.get("signature").asString())));
        return new LiftVerifier.Proof(
                body.get("trustDocument").asString(),
                body.get("technicalRootKey").asString(),
                body.get("technicalSignature").asString(),
                body.get("financialRootKey").asString(),
                body.get("financialSignature").asString(),
                approvals,
                body.get("authorization").asString(),
                body.get("authorizationSignature").asString());
    }

    private LiftVerifier.Verified verifyAsTransactions(JsonNode body) {
        ReopeningVerifier.Policy policy = new ReopeningVerifier.Policy(
                TrustFixtures.ENVIRONMENT,
                TrustFixtures.DEPLOYMENT,
                Set.of(control.technicalRoot.fingerprint()),
                Set.of(control.financialRoot.fingerprint()),
                1);
        return LiftVerifier.verify(proofOf(body), policy, control.statePublicKey(), control.clock.now());
    }

    private byte[] appliedStatement(LiftVerifier.Verified verified) {
        return LiftStatements.Applied.bytes(
                driver.incident.toString(),
                driver.epoch(),
                FINDING,
                verified.request().digest(),
                verified.authorizationDigest());
    }

    /** The whole lift up to its authorization. */
    private LiftVerifier.Verified lifted() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());
        approveTechnical(request).ok();
        approveFinancial(request).ok();
        return verifyAsTransactions(authorize().ok().body());
    }

    @Test
    void aLiftIsRequestedApprovedAuthorizedAndAppliedAndThenTheIncidentCanBeFrozen() {
        LiftVerifier.Verified verified = lifted();

        // What Transactions verifies for itself is exactly the request that the control plane built from its evidence.
        LiftStatements.Request request = verified.request();
        assertThat(request.findingId()).isEqualTo(FINDING);
        assertThat(request.scope()).isEqualTo(SCOPE);
        assertThat(request.disposition()).isEqualTo("ORIGINAL_INTENT_RESOLVED");
        assertThat(request.basisRunId()).isEqualTo("run-2");
        assertThat(request.quarantineIncident()).isEqualTo(driver.incident.toString());
        assertThat(request.quarantineProposal()).isEqualTo(proposal(operation));

        // Authorized and not applied: the incident is not frozen.
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "LIFT_NOT_APPLIED");

        // Transactions states that it applied it. Stating it again changes nothing.
        byte[] statement = appliedStatement(verified);
        driver.transactions(statement).ok();
        driver.transactions(statement).ok();
        assertThat(control.rows("SELECT kind FROM control_log WHERE kind LIKE 'LIFT%' ORDER BY seq"))
                .containsExactly(
                        "LIFT_REQUESTED",
                        "LIFT_APPROVAL_SUBMITTED",
                        "LIFT_APPROVAL_SUBMITTED",
                        "LIFT_AUTHORIZED",
                        "LIFT_APPLIED");

        driver.advance("AWAITING_AUTHORIZATION").ok();
        // The evidence that the authorities sign names the lift.
        assertThat(driver.binding().ok().text("evidenceDocument")).contains("\nlifts=1:");
    }

    @Test
    void anIncidentWithoutALiftHasADocumentWithoutALiftsLine() {
        driver.toAwaiting();

        assertThat(driver.binding().ok().text("evidenceDocument")).doesNotContain("lifts=");
    }

    @Test
    void theApplicationOfALiftIsStatedOnlyByTransactionsAndOnlyForTheLiftThatWasAuthorized() {
        LiftVerifier.Verified verified = lifted();
        byte[] statement = appliedStatement(verified);

        // Another service, an operator and an anonymous caller may not state it.
        driver.submit(ControlCluster.serviceToken("reconciliation"), statement).refused(403, "FORBIDDEN");
        driver.operator(statement).refused(403, "FORBIDDEN");
        // A statement of another lift request or authorization is not the lift that was authorized.
        driver.transactions(LiftStatements.Applied.bytes(
                        driver.incident.toString(),
                        driver.epoch(),
                        FINDING,
                        "0".repeat(64),
                        verified.authorizationDigest()))
                .refused(409, "LIFT_APPLIED_MISMATCH");
        driver.transactions(LiftStatements.Applied.bytes(
                        driver.incident.toString(),
                        driver.epoch(),
                        FINDING,
                        verified.request().digest(),
                        "0".repeat(64)))
                .refused(409, "LIFT_APPLIED_MISMATCH");
        driver.transactions(LiftStatements.Applied.bytes(
                        driver.incident.toString(),
                        driver.epoch() + 1,
                        FINDING,
                        verified.request().digest(),
                        verified.authorizationDigest()))
                .refused(409, "LIFT_APPLIED_MISMATCH");
        driver.transactions(LiftStatements.Applied.bytes(
                        driver.incident.toString(),
                        driver.epoch(),
                        "finding-9",
                        verified.request().digest(),
                        verified.authorizationDigest()))
                .refused(409, "LIFT_NOT_AUTHORIZED");
        assertThat(control.rows("SELECT count(*) FROM lift_authorization WHERE applied_digest IS NOT NULL"))
                .containsExactly("0");
        driver.transactions(statement).ok();
    }

    @Test
    void aLiftOfAQuarantineThatTransactionsNeverStatedAsAppliedIsRefused() {
        driver.toReconciling(0);
        driver.run(SCOPE, "run-1", 0, "DISCREPANCIES", FINDING + "#").ok();
        driver.transactions(quarantine(FINDING)).ok();
        laterPassedRun("run-2");

        requestLift().refused(409, "QUARANTINE_NOT_APPLIED");
        // And one that was never kept at all.
        control.post(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + driver.incident + "/lifts/finding-9", Map.of())
                .refused(409, "QUARANTINE_NOT_KEPT");
    }

    @Test
    void aLiftNeedsALaterRunThatPassedAndIsStillTheNewestWithNothingOutstanding() {
        reconcilingWithAQuarantine();
        // The run that found the finding is the newest run: it cannot show the finding resolved.
        requestLift().refused(409, "LIFT_BASIS_NOT_PASSED");
        // A run that began and was never kept is outstanding.
        driver.ticketSequence(SCOPE);
        laterPassedRun("run-3");
        // run-3 holds a ticket above the outstanding one? It took the next ticket, so the outstanding one was
        // superseded.
        requestLift().ok();
        // A ticket after the passed run leaves a run outstanding again.
        driver.ticketSequence(SCOPE);
        requestLift().refused(409, "LIFT_BASIS_STALE");
    }

    @Test
    void aRunThatDoesNotPassIsNoBasis() {
        reconcilingWithAQuarantine();
        driver.run(SCOPE, "run-2", 0, "DISCREPANCIES", "finding-2").ok();

        requestLift().refused(409, "LIFT_BASIS_NOT_PASSED");
    }

    @Test
    void aBasisThatAnotherRunReplacedAfterTheRequestIsStaleForTheApprovalsAndForTheAuthorization() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());
        approveTechnical(request).ok();

        // A later run replaces the basis: the approval that was given names a run that is no longer the newest.
        laterPassedRun("run-3");
        approveFinancial(request).refused(409, "LIFT_REQUEST_STALE");
        authorize().refused(409, "LIFT_REQUEST_STALE");
        assertThat(binding().ok().body().get("current").asBoolean()).isFalse();

        // Asking again builds a new request on the new basis. The old approvals count for nothing on it.
        LiftStatements.Request renewed = requestOf(requestLift().ok());
        assertThat(renewed.basisRunId()).isEqualTo("run-3");
        assertThat(renewed.digest()).isNotEqualTo(request.digest());
        approveFinancial(renewed).ok();
        authorize().refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        approveTechnical(renewed).ok();
        verifyAsTransactions(authorize().ok().body());
    }

    @Test
    void anIdenticalRequestReturnsTheFirstRecord() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");

        ControlHarness.Answer first = requestLift().ok();
        ControlHarness.Answer second = requestLift().ok();

        assertThat(second.text("requestDigest")).isEqualTo(first.text("requestDigest"));
        assertThat(control.rows("SELECT count(*) FROM lift_request")).containsExactly("1");
        assertThat(control.rows("SELECT count(*) FROM control_log WHERE kind = 'LIFT_REQUESTED'"))
                .containsExactly("1");
    }

    @Test
    void anApprovalIsRefusedWhenItIsReplayedExpiredOrNotOfTheRequest() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());
        Map<String, String> technical =
                signed(request, control.alice, control.technicalKey, AuthorizationFixtures.nonce());
        approve(technical).ok();

        // The same nonce again, in the same statement or in a new one.
        approve(technical).refused(409, "APPROVAL_REPLAYED");
        // Another valid approval of the same authority while one is pending.
        approveTechnical(request).refused(409, "APPROVAL_ALREADY_PENDING");

        // An approval of a request that this control plane never built.
        LiftStatements.Request unknown =
                LiftStatements.Request.parse(new String(request.bytes(), StandardCharsets.UTF_8)
                        .replace("basis-run-id=run-2", "basis-run-id=run-7")
                        .getBytes(StandardCharsets.UTF_8));
        approveFinancial(unknown).refused(409, "LIFT_REQUEST_UNKNOWN");

        // The pending approval expires, and the same authority may approve again.
        Map<String, String> expiring =
                signed(request, control.bob, control.financialKey, AuthorizationFixtures.nonce());
        control.clock.advance(java.time.Duration.ofHours(2));
        approveTechnical(request).ok();
        // An approval that was signed for an hour that has passed is refused.
        approve(expiring).refused(403, "APPROVAL_EXPIRED");
    }

    @Test
    void anApprovalSignedWithAnotherKeyOrOfAnotherRoleIsRefused() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());

        approve(signed(request, control.alice, control.financialKey, AuthorizationFixtures.nonce()))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        approve(signed(request, control.bob, control.technicalKey, AuthorizationFixtures.nonce()))
                .refused(403, "RECOVERY_AUTHORIZATION_INVALID");
        assertThat(control.rows("SELECT count(*) FROM lift_approval")).containsExactly("0");
        assertThat(control.rows("SELECT count(*) FROM control_log WHERE kind = 'LIFT_APPROVAL_REFUSED'"))
                .containsExactly("2");
    }

    @Test
    void aSecondLiftOfTheSameQuarantineIsAConflictAndTheSameAuthorizationIsReturnedAgain() {
        LiftVerifier.Verified verified = lifted();

        ControlHarness.Answer again = authorize().ok();
        assertThat(verifyAsTransactions(again.body()).authorizationDigest()).isEqualTo(verified.authorizationDigest());
        assertThat(control.rows("SELECT count(*) FROM lift_authorization")).containsExactly("1");
        requestLift().ok();
        assertThat(control.rows("SELECT count(*) FROM lift_request")).containsExactly("1");

        // Another incident may not lift the same quarantine again.
        RecoveryDriver later = new RecoveryDriver(control);
        later.toReconciling(0);
        later.run(SCOPE, "run-1", 0, "PASSED").ok();
        control.post(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + later.incident + "/lifts/" + FINDING, Map.of())
                .refused(409, "LIFT_CONFLICT");
    }

    @Test
    void aQuarantineOfAnEarlierIncidentIsLiftedInTheLaterIncidentThatReconciles() {
        reconcilingWithAQuarantine();
        UUID earlier = driver.incident;

        RecoveryDriver later = new RecoveryDriver(control);
        later.toReconciling(0);
        later.run(SCOPE, "run-1", 0, "PASSED").ok();
        ControlHarness.Answer requested = control.post(
                        ControlCluster.RECOVERY_OPERATOR,
                        "/incidents/" + later.incident + "/lifts/" + FINDING,
                        Map.of())
                .ok();

        LiftStatements.Request request = requestOf(requested);
        assertThat(request.incident()).isEqualTo(later.incident.toString());
        assertThat(request.quarantineIncident()).isEqualTo(earlier.toString());
        assertThat(request.epoch()).isGreaterThan(request.quarantineEpoch());
        // The earlier incident, no longer the current one, cannot be lifted in.
        control.post(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + earlier + "/lifts/" + FINDING, Map.of())
                .refused(409, "INCIDENT_SUPERSEDED");
    }

    @Test
    void aLiftIsRefusedOutsideTheReconcilingPhase() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        requestLift().ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();

        requestLift().refused(409, "RECOVERY_PHASE_BLOCKED");
        authorize().refused(409, "RECOVERY_PHASE_BLOCKED");
        binding().ok();
    }

    @Test
    void theCallersWhoHoldTheWrongPermissionAreRefused() {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());

        control.post(ControlCluster.APPROVAL_SUBMITTER, liftPath(""), Map.of()).refused(403, "FORBIDDEN");
        control.post(ControlCluster.serviceToken("transactions"), liftPath("/authorize"), Map.of())
                .refused(403, "FORBIDDEN");
        control.post(
                        ControlCluster.RECOVERY_OPERATOR,
                        liftPath("/approvals"),
                        signed(request, control.alice, control.technicalKey, AuthorizationFixtures.nonce()))
                .refused(403, "FORBIDDEN");
        assertThat(control.post(null, liftPath(""), Map.of()).status()).isEqualTo(401);
        assertThat(control.get(null, liftPath("/binding")).status()).isEqualTo(401);
    }

    @Test
    void concurrentApprovalsOfOneAuthorityAreTakenOneAtATime() throws Exception {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());

        List<CompletableFuture<ControlHarness.Answer>> attempts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Map<String, String> signed =
                    signed(request, control.alice, control.technicalKey, AuthorizationFixtures.nonce());
            attempts.add(CompletableFuture.supplyAsync(() -> approve(signed)));
        }
        List<Integer> statuses = new ArrayList<>();
        for (CompletableFuture<ControlHarness.Answer> attempt : attempts) {
            statuses.add(attempt.get().status());
        }

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status == 409).hasSize(3);
        assertThat(control.rows("SELECT count(*) FROM lift_approval")).containsExactly("1");
    }

    @Test
    void concurrentAuthorizationsGiveOneAuthorization() throws Exception {
        reconcilingWithAQuarantine();
        laterPassedRun("run-2");
        LiftStatements.Request request = requestOf(requestLift().ok());
        approveTechnical(request).ok();
        approveFinancial(request).ok();

        List<CompletableFuture<ControlHarness.Answer>> attempts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            attempts.add(CompletableFuture.supplyAsync(this::authorize));
        }
        List<String> digests = new ArrayList<>();
        for (CompletableFuture<ControlHarness.Answer> attempt : attempts) {
            digests.add(verifyAsTransactions(attempt.get().ok().body()).authorizationDigest());
        }

        assertThat(Set.copyOf(digests)).hasSize(1);
        assertThat(control.rows("SELECT count(*) FROM lift_authorization")).containsExactly("1");
    }

    @Test
    void anInterruptedLiftIsRepairedByStatingItAgainAfterARestartOfTheControlPlane() {
        LiftVerifier.Verified verified = lifted();
        // The control plane stops between the authorization and the statement that it was applied.
        control.restart();
        driver.advance("AWAITING_AUTHORIZATION").refused(409, "LIFT_NOT_APPLIED");

        driver.transactions(appliedStatement(verified)).ok();
        driver.advance("AWAITING_AUTHORIZATION").ok();
    }

    @Test
    void theRecordsOfALiftAreAppendOnlyAndItsAuthorizationChangesOnlyByBeingStatedApplied() {
        lifted();

        for (String sql : List.of(
                "DELETE FROM lift_request",
                "UPDATE lift_request SET finding_id = 'x'",
                "DELETE FROM lift_approval",
                "UPDATE lift_approval SET role = 'FINANCIAL'",
                "DELETE FROM lift_authorization",
                "UPDATE lift_authorization SET finding_id = 'x'",
                "UPDATE lift_authorization SET applied_digest = repeat('1', 64)",
                "TRUNCATE lift_approval")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> control.execute("control_app", sql))
                    .as(sql)
                    .isInstanceOf(IllegalStateException.class);
        }
        // The one legal change, once.
        control.execute(
                "control_app", "UPDATE lift_authorization SET applied_digest = repeat('1', 64), applied_log_seq = 1");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> control.execute(
                        "control_app",
                        "UPDATE lift_authorization SET applied_digest = repeat('2', 64), applied_log_seq = 2"))
                .isInstanceOf(IllegalStateException.class);
    }
}
