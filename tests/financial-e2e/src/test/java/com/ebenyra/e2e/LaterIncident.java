package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Response;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The steps of an incident that restores nothing and reconciles, and of the governed lift that such an incident makes
 * possible (ADR-021), against the real recovery control plane and the real services. {@code QuarantineLiftEndToEndIT}
 * and the disaster-recovery drill both use it, so that the two cannot drift apart. The authorities are the sandbox
 * bootstrap program with file keys that it generates: they are not people and their keys are not in custody.
 */
final class LaterIncident {

    static final String CONTROL = "/v1/recovery-control";
    private static final String OPERATOR = RealControlPlane.token("recovery-operator");

    private final RealControlPlane real;
    private final Kernel kernel;
    private final Supplier<ConfigurableApplicationContext> reconciliation;
    private final URI control;

    LaterIncident(RealControlPlane real, Supplier<ConfigurableApplicationContext> reconciliation) {
        this.real = real;
        this.kernel = real.kernel;
        this.reconciliation = reconciliation;
        this.control = Kernel.url(real.control);
    }

    void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        eventually(() -> what, seconds, condition);
    }

    void eventually(Supplier<String> what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what.get()).isBefore(deadline);
            Thread.sleep(500);
        }
    }

    Response operate(String path, Object body) {
        return kernel.post(control, OPERATOR, CONTROL + path, body, Map.of());
    }

    String state(String field) {
        return kernel.get(control, OPERATOR, CONTROL + "/state").text(field);
    }

    void advance(UUID incident, String phase) throws InterruptedException {
        AtomicReference<Response> last = new AtomicReference<>();
        eventually(
                () -> "the incident moves to " + phase + "; the last answer was "
                        + last.get().body(),
                180,
                () -> {
                    last.set(operate("/incidents/" + incident + "/phase", Map.of("phase", phase)));
                    return last.get().status() == 200;
                });
    }

    void awaitGates(String gate) throws InterruptedException {
        for (String service : RealControlPlane.FINANCIAL) {
            eventually(
                    "the gate of " + service + " is " + gate,
                    120,
                    () -> RealControlPlane.gate(service).equals(gate));
        }
    }

    Path work(String name) {
        return Path.of(real.keys(), "work", name);
    }

    static void refused(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).as(response.body().toString()).isEqualTo(code);
    }

    /** The two authorities approve the reopening of the incident that the evidence of the control plane describes. */
    void reopen(UUID incident) throws Exception {
        Files.writeString(work("incident"), incident.toString());
        RealControlPlane.run("binding", real.keys(), control.toString());
        RealControlPlane.run("sign-approval", real.keys(), "technical");
        RealControlPlane.run("sign-approval", real.keys(), "financial");
        RealControlPlane.run("submit-approvals", real.keys(), control.toString());
        Response reopened = operate("/incidents/" + incident + "/reopen", Map.of());
        assertThat(reopened.status()).as(reopened.body().toString()).isEqualTo(200);
        long epoch = Long.parseLong(state("epoch"));
        awaitGates(epoch + "|OPEN");
        eventually("intake opens", 120, () -> state("intake").equals("true"));
    }

    /** An incident that restored nothing, taken to the reconciliation phase through the real reassertion. */
    UUID reconciling(String reason) throws Exception {
        UUID incident = UUID.randomUUID();
        assertThat(operate("/incidents", Map.of("incidentId", incident.toString(), "reason", reason))
                        .status())
                .isEqualTo(200);
        Files.writeString(work("incident"), incident.toString());
        long epoch = Long.parseLong(state("epoch"));
        eventually(
                "the services acknowledge a fenced gate",
                180,
                () -> state("phase").equals("FENCED"));
        assertThat(operate(
                                "/incidents/" + incident + "/restore-declaration",
                                Map.of("checkpointSequence", 0, "restoredServices", List.of()))
                        .status())
                .isEqualTo(200);
        advance(incident, "REASSERTING");
        awaitGates(epoch + "|REASSERTING");
        Response reasserted = Kernel.await(
                java.time.Duration.ofSeconds(180),
                () -> kernel.post(
                        kernel.transactionsUri(),
                        Kernel.RESTORE_ALL_OPERATOR,
                        "/v1/money/restore/reassertions",
                        Map.of("incidentId", incident)),
                answer -> answer.status() != 503
                        && (answer.status() != 200
                                || answer.body().path("settled").asBoolean()));
        assertThat(reasserted.status()).as(reasserted.body().toString()).isEqualTo(200);
        assertThat(reasserted.body().path("evidenceKept").asBoolean())
                .as(reasserted.body().toString())
                .isTrue();
        advance(incident, "RECONCILING");
        // The services hold a lease of the new phase within a moment.
        Thread.sleep(2_000);
        return incident;
    }

    /** A recovery run of the default scope of the kernel under the ticket that the run takes for itself. */
    Response recoveryRun(UUID incident) {
        return Kernel.await(
                () -> kernel.post(
                        Kernel.url(reconciliation.get()),
                        OPERATIONS,
                        "/v1/reconciliation/recovery-runs",
                        kernel.body("incidentId", incident, "checkpointSequence", 0)),
                answer -> answer.status() != 503);
    }

    /**
     * The request of the lift, the two approvals of the authorities and the authorization of the control plane. Returns
     * the proof that Transactions verifies for itself.
     */
    Response authorizedLift(UUID incident, String finding) throws Exception {
        Response request = operate("/incidents/" + incident + "/lifts/" + finding, Map.of());
        assertThat(request.status()).as(request.body().toString()).isEqualTo(200);
        assertThat(request.body().get("current").asBoolean()).isTrue();
        Files.writeString(work("lift-request"), kernel.json.writeValueAsString(request.body()));
        RealControlPlane.run("sign-lift", real.keys(), "technical");
        RealControlPlane.run("sign-lift", real.keys(), "financial");
        RealControlPlane.run("submit-lift-approvals", real.keys(), control.toString(), finding);
        Response authorized = operate("/incidents/" + incident + "/lifts/" + finding + "/authorize", Map.of());
        assertThat(authorized.status()).as(authorized.body().toString()).isEqualTo(200);
        return authorized;
    }

    /** Transactions verifies the proof against its own roots and records the lift. */
    Response applyLift(UUID incident, String finding, Response authorized) {
        return kernel.post(
                kernel.transactionsUri(),
                Kernel.LIFT_OPERATOR,
                "/v1/money/restore/incidents/" + incident + "/quarantines/" + finding + "/lift",
                Map.of("tenantId", kernel.tenant, "bookId", kernel.book, "proof", authorized.body()));
    }
}
