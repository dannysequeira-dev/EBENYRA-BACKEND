package com.ebenyra.recoverycontrol;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.recoverycontrol.application.IncidentService;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Plays the operator and the four services through one incident over HTTP. The services are
 * simulated: no financial service obeys this control plane yet.
 */
final class RecoveryDriver {

    static final List<String> SERVICES =
            Arrays.stream(Participant.values()).map(Participant::code).toList();

    private final ControlHarness control;
    final UUID incident;
    private long epoch;
    private List<String> scopes;

    RecoveryDriver(ControlHarness control) {
        this(control, UUID.randomUUID(), 0);
    }

    private RecoveryDriver(ControlHarness control, UUID incident, long epoch) {
        this.control = control;
        this.incident = incident;
        this.epoch = epoch;
    }

    /** Another caller of the same incident, as when two operators act at once. */
    RecoveryDriver sibling() {
        return new RecoveryDriver(control, incident, epoch);
    }

    ControlHarness control() {
        return control;
    }

    long epoch() {
        return epoch;
    }

    EvidenceFixtures evidence() {
        return new EvidenceFixtures(incident, epoch);
    }

    ControlHarness.Answer initiate() {
        ControlHarness.Answer answer = control.post(
                        ControlCluster.RECOVERY_OPERATOR,
                        "/incidents",
                        Map.of("incidentId", incident.toString(), "reason", "synthetic drill"))
                .ok();
        epoch = answer.number("epoch");
        return answer;
    }

    static String challenge() {
        return Digests.sha256Hex(UUID.randomUUID().toString()).substring(0, 32);
    }

    ControlHarness.Answer lease(String service, String challenge, long gateEpoch, String gatePhase, long watermark) {
        Map<String, Object> body = new HashMap<>();
        body.put("service", service);
        body.put("challenge", challenge);
        body.put("gateEpoch", gateEpoch);
        body.put("gatePhase", gatePhase);
        body.put("watermark", watermark);
        return control.post(ControlCluster.serviceToken(service), "/leases", body);
    }

    /** A lease verified as a service would verify it. */
    LeaseStatement leased(String service, long gateEpoch, String gatePhase) {
        return leased(service, gateEpoch, gatePhase, 1);
    }

    LeaseStatement leased(String service, long gateEpoch, String gatePhase, long watermark) {
        String challenge = challenge();
        ControlHarness.Answer answer =
                lease(service, challenge, gateEpoch, gatePhase, watermark).ok();
        return LeaseStatement.verified(
                answer.text("statement"),
                answer.text("signature"),
                new LeaseStatement.Expected(
                        TrustFixtures.ENVIRONMENT,
                        TrustFixtures.DEPLOYMENT,
                        service,
                        challenge,
                        control.statePublicKey(),
                        0,
                        gateEpoch));
    }

    void report(String gatePhase, String... services) {
        for (String service : services) {
            leased(service, epoch, gatePhase);
        }
    }

    void reportAll(String gatePhase) {
        report(gatePhase, SERVICES.toArray(String[]::new));
    }

    boolean completeFencing() {
        return control.bean(IncidentService.class).completeFencing();
    }

    void fence() {
        reportAll("FENCED");
        control.clock.advance(Duration.ofSeconds(18));
        if (!completeFencing()) {
            throw new IllegalStateException("The incident did not become fenced");
        }
    }

    private ControlHarness.Answer operate(String path, Object body) {
        return control.post(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + incident + path, body);
    }

    /** The scope list that the declaration sends, as sent: a repeated or a null entry is for the use case to refuse. */
    RecoveryDriver scopes(List<String> scopes) {
        this.scopes = scopes;
        return this;
    }

    ControlHarness.Answer declare(long checkpointSequence, String... restored) {
        Map<String, Object> body = new HashMap<>();
        body.put("checkpointSequence", checkpointSequence);
        body.put("restoredServices", List.of(restored));
        if (scopes != null) {
            body.put("scopes", scopes);
        }
        return operate("/restore-declaration", body);
    }

    ControlHarness.Answer view() {
        return control.get(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + incident);
    }

    ControlHarness.Answer advance(String phase) {
        return operate("/phase", Map.of("phase", phase));
    }

    ControlHarness.Answer submit(String token, byte[] statement) {
        return control.post(
                token, "/incidents/" + incident + "/evidence", Map.of("statement", ControlHarness.base64(statement)));
    }

    ControlHarness.Answer transactions(byte[] statement) {
        return submit(ControlCluster.serviceToken("transactions"), statement);
    }

    ControlHarness.Answer reconciliation(byte[] statement) {
        return submit(ControlCluster.serviceToken("reconciliation"), statement);
    }

    /** A ticket for a run of the scope, which is {@code tenant.book}. */
    ControlHarness.Answer ticket(String scope) {
        String[] parts = scope.split("[.]", 2);
        return control.post(
                ControlCluster.serviceToken("reconciliation"),
                "/incidents/" + incident + "/runs",
                Map.of("tenantId", parts[0], "bookId", parts[1]));
    }

    /** Asks for the next ticket of the scope and returns its sequence. */
    long ticketSequence(String scope) {
        return ticket(scope).ok().number("runSequence");
    }

    /** A run of a scope as Reconciliation states it: it takes a ticket first, so that it is the newest of its scope. */
    ControlHarness.Answer run(String scope, String runId, long checkpoint, String status, String... findings) {
        long sequence = ticketSequence(scope);
        return reconciliation(evidence().run(sequence, scope, runId, checkpoint, status, findings));
    }

    /** A run/3 that read these pending operations in its scope, under a ticket that it takes first. */
    ControlHarness.Answer runReading(
            String scope, String runId, long checkpoint, String status, List<String> pending, String... findings) {
        long sequence = ticketSequence(scope);
        // The run identifier names its ticket in the fixtures; the statement states the one that it holds.
        return reconciliation(
                evidence().runReadingPending(sequence, scope, runId, checkpoint, status, pending, findings));
    }

    ControlHarness.Answer operator(byte[] statement) {
        return submit(ControlCluster.RECOVERY_OPERATOR, statement);
    }

    ControlHarness.Answer binding() {
        return control.get(ControlCluster.RECOVERY_OPERATOR, "/incidents/" + incident + "/binding");
    }

    void toReasserting(long checkpointSequence, String... restored) {
        initiate();
        fence();
        declare(checkpointSequence, restored).ok();
        reportAll("REASSERTING");
        advance("REASSERTING").ok();
    }

    void toReconciling(long checkpointSequence, String... restored) {
        toReasserting(checkpointSequence, restored);
        transactions(evidence().pass(1, 0)).ok();
        advance("RECONCILING").ok();
    }

    /** One whole recovery of nothing, up to the point where the two authorities decide. */
    void toAwaiting() {
        toReconciling(0);
        run(EvidenceFixtures.SCOPE_A, "run-1", 0, "PASSED").ok();
        advance("AWAITING_AUTHORIZATION").ok();
    }

    /** What an authority renders from the binding of this incident. */
    AuthorizationFixtures.Draft approval(TrustFixtures.Block authority) {
        return AuthorizationFixtures.approval(binding().ok().body(), authority, control.clock.now());
    }

    ControlHarness.Answer approve(Map<String, String> signed) {
        return control.post(ControlCluster.APPROVAL_SUBMITTER, "/incidents/" + incident + "/approvals", signed);
    }

    void approveBoth() {
        approve(approval(control.alice).signedBy(control.technicalKey)).ok();
        approve(approval(control.bob).signedBy(control.financialKey)).ok();
    }

    ControlHarness.Answer reopen() {
        return operate("/reopen", Map.of());
    }

    void toOpen() {
        toAwaiting();
        approveBoth();
        reopen().ok();
    }

    String phase() {
        return control.value("SELECT phase FROM control_head");
    }
}
