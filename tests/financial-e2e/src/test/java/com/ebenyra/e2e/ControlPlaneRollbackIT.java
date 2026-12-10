package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.recoverycontrol.adapter.out.anchor.SandboxFileHeadAnchor;
import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The independent anchor of control head commitments (ADR-023) against the real recovery control plane and a real
 * PostgreSQL: the control plane commits where it is, a restore of its database is detected, a shrinking or damaged anchor
 * stops every lease, an outage stops openings and not fencing, and a crash between the local commit and the append is
 * anchored at the next opening.
 *
 * <p>What is real: the control plane with its production code and database, the restore (a copy of the database from a
 * snapshot taken earlier, replacing the live one), and the chain of commitments. What is a stand-in: the anchor itself is
 * the sandbox file adapter, which is no independent failure domain and no write-once store, so this proves the behaviour of
 * the control plane toward an anchor, not the independence of one. The services are not started here: a lease is asked
 * for by the test, with the credential of the Wallet.
 */
class ControlPlaneRollbackIT {

    private static final String DATABASE = "db_e2e_real_control";
    private static final String SNAPSHOT = "db_e2e_rollback_snapshot";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private Path keys;
    private Path anchorFile;
    private Path anchorKeyFile;
    private String anchorPublicKey;
    private String technical;
    private String financial;
    private ConfigurableApplicationContext control;
    private long watermark;

    @BeforeEach
    void freshControlPlane() throws Exception {
        keys = Files.createTempDirectory("rollback-keys");
        RealControlPlane.run("keys", keys.toString());
        technical = RealControlPlane.setting(keys, "EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS");
        financial = RealControlPlane.setting(keys, "EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS");
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path folder = Files.createDirectories(keys.resolve("anchor"));
        anchorKeyFile = folder.resolve("anchor.der");
        Files.write(anchorKeyFile, pair.getPrivate().getEncoded());
        anchorFile = folder.resolve("anchor.log");
        anchorPublicKey = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        RealControlPlane.freshControlDatabase();
        control = startWithAnchor();
        // The trust document of the sandbox is registered, so that the control plane serves its environment. No service
        // runs here and no incident is open: the head stays in the legacy phase until a test starts an incident.
        RealControlPlane.run("trust-document", keys.toString());
        RealControlPlane.run("sign-trust", keys.toString(), "technical");
        RealControlPlane.run("sign-trust", keys.toString(), "financial");
        RealControlPlane.run("submit-trust", keys.toString(), RealControlPlane.url(control));
    }

    @AfterEach
    void stop() throws Exception {
        if (control != null) {
            control.close();
        }
        admin("DROP DATABASE IF EXISTS " + SNAPSHOT + " WITH (FORCE)");
    }

    private ConfigurableApplicationContext startWithAnchor() {
        return RealControlPlane.startControl(
                keys,
                technical,
                financial,
                "--EBENYRA_RECOVERY_ANCHOR_ENABLED=true",
                "--EBENYRA_RECOVERY_ANCHOR_SANDBOX_ACKNOWLEDGED=true",
                "--EBENYRA_RECOVERY_ANCHOR_SANDBOX_FILE=" + anchorFile,
                "--EBENYRA_RECOVERY_ANCHOR_PUBLIC_KEY=" + anchorPublicKey,
                "--EBENYRA_RECOVERY_ANCHOR_SIGNING_KEY_FILE=" + anchorKeyFile,
                "--ebenyra.recovery-control.anchor.verify-every=500ms",
                "--ebenyra.recovery-control.anchor.grace=3s");
    }

    private static void admin(String sql) throws SQLException {
        try (Connection connection = RealControlPlane.administrator(
                        RealControlPlane.CONTROL_HOST, "postgres", "control_admin", "control-admin-synthetic");
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    // ---- the control plane over HTTP ----

    private record Answer(int status, JsonNode body) {
        String code() {
            return body.get("code").asString();
        }
    }

    private Answer call(String method, String token, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(RealControlPlane.url(control) + path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30));
        request = method.equals("GET") ? request.GET() : request.POST(HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), JSON.readTree(response.body()));
    }

    private String state(String field) throws Exception {
        Answer answer = call("GET", RealControlPlane.token("recovery-operator"), "/v1/recovery-control/state", null);
        assertThat(answer.status()).isEqualTo(200);
        return answer.body().get(field).asString();
    }

    /** A lease for the Wallet, as a service that never left epoch 0 asks for it. */
    private Answer lease() throws Exception {
        String body = "{\"service\":\"wallet\",\"challenge\":\""
                + UUID.randomUUID().toString().replace("-", "")
                + "\",\"gateEpoch\":0,\"gatePhase\":\"OPEN\",\"watermark\":" + (++watermark) + "}";
        return call("POST", RealControlPlane.token("recovery-wallet"), "/v1/recovery-control/leases", body);
    }

    private void startIncident() throws Exception {
        Answer started = call(
                "POST",
                RealControlPlane.token("recovery-operator"),
                "/v1/recovery-control/incidents",
                "{\"incidentId\":\"" + UUID.randomUUID()
                        + "\",\"reason\":\"anchor test: an incident for new log entries\"}");
        assertThat(started.status()).isEqualTo(200);
    }

    private AnchoredCommitment anchored() {
        return new SandboxFileHeadAnchor(anchorFile, anchorPublicKey).latest().orElseThrow();
    }

    private long gauge(String name) {
        return (long) control.getBean(MeterRegistry.class).find(name).gauge().value();
    }

    private static void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what).isBefore(deadline);
            Thread.sleep(250);
        }
    }

    private void awaitRefusal(String code) throws Exception {
        eventually("every lease is refused as " + code, 30, () -> {
            try {
                Answer answer = lease();
                return answer.status() != 200 && code.equals(answer.code());
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    // ---- the tests ----

    @Test
    void theControlPlaneCommitsWhereItIsWhenItGivesALease() throws Exception {
        Answer given = lease();

        assertThat(given.status()).as(given.body().toString()).isEqualTo(200);
        AnchoredCommitment newest = anchored();
        assertThat(newest.commitment().environment()).isEqualTo("sandbox");
        assertThat(newest.commitment().deployment()).isEqualTo(RealControlPlane.DEPLOYMENT);
        // The commitment pins the very control log entry that the lease states.
        assertThat(state("controlHead"))
                .isEqualTo(newest.commitment().logSequence() + ":"
                        + newest.commitment().logDigest());
        assertThat(gauge("ebenyra.recovery.anchor.enabled")).isEqualTo(1L);
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isZero();
    }

    @Test
    void aRestoredControlPlaneDatabaseIsDetectedAndNoLeaseIsGivenAfterIt() throws Exception {
        assertThat(lease().status()).isEqualTo(200);
        long committedBefore = anchored().commitment().logSequence();
        control.close();
        admin("CREATE DATABASE " + SNAPSHOT + " TEMPLATE " + DATABASE + " OWNER control_owner");

        // The control plane goes on: an incident adds entries to its log, and the fencing lease commits them.
        control = startWithAnchor();
        startIncident();
        assertThat(lease().status()).isEqualTo(200);
        long committedAfter = anchored().commitment().logSequence();
        assertThat(committedAfter).isGreaterThan(committedBefore);
        control.close();

        // The disaster: the database is replaced with the snapshot. Its log ends where it ended when the snapshot was
        // taken.
        admin("DROP DATABASE " + DATABASE + " WITH (FORCE)");
        admin("CREATE DATABASE " + DATABASE + " TEMPLATE " + SNAPSHOT + " OWNER control_owner");
        admin("REVOKE CONNECT, TEMPORARY ON DATABASE " + DATABASE + " FROM PUBLIC");
        admin("GRANT CONNECT ON DATABASE " + DATABASE + " TO control_app");
        control = startWithAnchor();

        awaitRefusal("RECOVERY_ANCHOR_ROLLBACK_DETECTED");
        Answer refused = lease();
        assertThat(refused.status()).isEqualTo(503);
        assertThat(refused.body().get("retryable").asBoolean()).isFalse();
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isEqualTo(1L);
        // Nothing was appended: a rolled back control plane writes nothing to the memory that caught it.
        assertThat(anchored().commitment().logSequence()).isEqualTo(committedAfter);
        // The detection is sticky: it does not go away by itself.
        Thread.sleep(2_000);
        assertThat(lease().code()).isEqualTo("RECOVERY_ANCHOR_ROLLBACK_DETECTED");
    }

    @Test
    void anAnchorThatShrinksStopsEveryLease() throws Exception {
        assertThat(lease().status()).isEqualTo(200);
        startIncident();
        assertThat(lease().status()).isEqualTo(200);
        List<String> lines = Files.readAllLines(anchorFile);
        assertThat(lines).hasSizeGreaterThanOrEqualTo(2);

        Files.write(anchorFile, List.of(lines.getFirst()));

        awaitRefusal("RECOVERY_ANCHOR_ROLLBACK_DETECTED");
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isEqualTo(1L);
    }

    @Test
    void anAnchorWhoseChainWasAlteredStopsEveryLease() throws Exception {
        assertThat(lease().status()).isEqualTo(200);
        String line = Files.readAllLines(anchorFile).getFirst();
        char at = line.charAt(30);

        Files.write(anchorFile, List.of(line.replace(at, at == 'A' ? 'B' : 'A')));

        awaitRefusal("RECOVERY_ANCHOR_ROLLBACK_DETECTED");
    }

    @Test
    void anOutageIsNotARollbackAndTheLeasesOfTheSafeDirectionContinue() throws Exception {
        assertThat(lease().status()).isEqualTo(200);
        Path aside = anchorFile.resolveSibling("anchor.aside");
        Files.move(anchorFile, aside);
        Files.createDirectory(anchorFile);

        // Past the grace period (three seconds here) and with every verification failing, leases that are not an
        // opening
        // are still given: the opening that is refused in this case is covered by AnchorServiceTest, because the head
        // reaches the open phase only through a full recovery with the four services.
        Thread.sleep(4_000);
        assertThat(lease().status()).isEqualTo(200);
        // An anchor that is down is not a rollback.
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isZero();
        assertThat(gauge("ebenyra.recovery.anchor.last.verified.timestamp.seconds"))
                .isPositive();

        // Fencing is the safe direction and is still given.
        startIncident();
        Answer fencing = lease();
        assertThat(fencing.status()).as(fencing.body().toString()).isEqualTo(200);

        Files.delete(anchorFile);
        Files.move(aside, anchorFile);
    }

    @Test
    void aCrashBetweenTheLocalCommitAndTheAppendIsAnchoredAtTheNextLease() throws Exception {
        assertThat(lease().status()).isEqualTo(200);
        startIncident();
        assertThat(lease().status()).isEqualTo(200);
        control.close();
        // The control plane committed locally and died before the append: the anchor does not hold the newest position.
        List<String> lines = Files.readAllLines(anchorFile);
        Files.write(anchorFile, lines.subList(0, lines.size() - 1));
        long behind = anchored().commitment().logSequence();

        control = startWithAnchor();
        Answer next = lease();

        assertThat(next.status()).as(next.body().toString()).isEqualTo(200);
        long localHead = Long.parseLong(state("controlHead").split(":")[0]);
        assertThat(anchored().commitment().logSequence()).isEqualTo(localHead).isGreaterThan(behind);
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isZero();
    }

    @Test
    void withNoAnchorConfiguredTheControlPlaneSaysSoAndGivesLeasesAsBefore() throws Exception {
        control.close();
        control = RealControlPlane.startControl(keys, technical, financial);

        Answer answer = lease();

        assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
        assertThat(gauge("ebenyra.recovery.anchor.enabled")).isZero();
        assertThat(gauge("ebenyra.recovery.anchor.rollback.detected")).isZero();
    }
}
