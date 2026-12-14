package com.ebenyra.e2e;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.common.recoverytrust.RecoveryApproval;
import com.ebenyra.common.recoverytrust.RecoveryTrust;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.common.recoverytrust.SignedStatements;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stand-in for the recovery control plane that the four services lease from in the tests. It is
 * not a shortcut around verification: the services verify what it sends exactly as they verify the
 * real one, with the same code. It signs states with a state key, and opens an epoch with two
 * approvals that two authority keys sign under a trust document that two roots sign, all generated
 * for the run and never stored. The services are configured with the public state key and the
 * fingerprints of the two roots only.
 *
 * <p>A test moves it through an incident and a reopening, makes it unreachable, or makes it sign
 * with another key. The real control plane is exercised by its own tests and by the image gate.
 */
final class TestControlPlane {

    static final String ENVIRONMENT = "sandbox";
    static final String DEPLOYMENT = "e2e";
    static final String TOKEN = "synthetic-test-control-token";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static TestControlPlane shared;

    /** What a service reported when it asked. */
    record Report(long gateEpoch, String gatePhase, long watermark) {}

    private final KeyPair stateKey = keys();
    private final KeyPair technicalRoot = keys();
    private final KeyPair financialRoot = keys();
    private final KeyPair alice = keys();
    private final KeyPair bob = keys();
    private final HttpServer server;
    private final Map<String, Report> reports = new ConcurrentHashMap<>();

    private volatile long epoch;
    private volatile long headSequence;
    private volatile String phase = "OPEN";
    private volatile boolean intake = true;
    private volatile String incident = UUID.randomUUID().toString();
    private volatile boolean reachable = true;
    private volatile int evidenceStatus = 200;
    private volatile int ticketStatus = 200;
    private final Map<String, Long> tickets = new ConcurrentHashMap<>();
    private final List<String> ticketRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<byte[]> evidence = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile long ttlMillis = 3_000;
    private volatile long leaseAnswerDelayMillis;
    private volatile KeyPair signer = stateKey;
    private volatile boolean withProof = true;
    private volatile Opening opening;
    private long openedEpoch = -1;

    /** The approvals of one reopening and the document that gives their keys. */
    private record Opening(
            byte[] trust, List<ReopeningVerifier.Approval> approvals, String authorization, Instant at) {}

    /** One control plane for the JVM of the tests, so that every service of every test agrees. */
    static synchronized TestControlPlane shared() {
        if (shared == null) {
            shared = new TestControlPlane();
        }
        return shared;
    }

    private TestControlPlane() {
        // Never below a gate that an earlier test class left behind.
        this.epoch = Math.max(1, highestGate("epoch"));
        // Never below the head that a gate left behind by an earlier test class has followed.
        this.headSequence = Math.max(9, highestGate("split_part(control_head, ':', 1)::bigint"));
        reopen();
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/v1/recovery-control/leases", this::lease);
        server.createContext("/v1/recovery-control/incidents/", this::evidence);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    private static KeyPair keys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String publicKey(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    private static String sign(KeyPair pair, byte[] bytes) {
        try {
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(pair.getPrivate());
            signature.update(bytes);
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long highestGate(String column) {
        long highest = 0;
        for (String service : List.of("wallet", "ledger", "transactions", "reconciliation")) {
            try (Connection connection = Kernel.connect(service, service + "_owner");
                    Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery("SELECT " + column + " FROM recovery_gate")) {
                if (rows.next()) {
                    highest = Math.max(highest, rows.getLong(1));
                }
            } catch (SQLException e) {
                // The database is not migrated yet: it has no gate and no epoch.
            }
        }
        return highest;
    }

    URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** The configuration of a service: public keys and fingerprints, never a private key. */
    List<String> arguments(String service) {
        return List.of(
                "--EBENYRA_RECOVERY_ENVIRONMENT=" + ENVIRONMENT,
                "--EBENYRA_RECOVERY_DEPLOYMENT=" + DEPLOYMENT,
                "--EBENYRA_RECOVERY_CONTROL_URL=" + uri(),
                "--EBENYRA_RECOVERY_TOKEN=" + TOKEN,
                "--EBENYRA_RECOVERY_STATE_PUBLIC_KEY=" + publicKey(stateKey),
                "--EBENYRA_RECOVERY_TECHNICAL_ROOT_FINGERPRINTS="
                        + SignedStatements.keyDigest(publicKey(technicalRoot)),
                "--EBENYRA_RECOVERY_FINANCIAL_ROOT_FINGERPRINTS="
                        + SignedStatements.keyDigest(publicKey(financialRoot)),
                "--ebenyra.fence.interval=300ms",
                "--ebenyra.fence.request-timeout=1s");
    }

    // ---- Control of the stand-in ----

    long epoch() {
        return epoch;
    }

    /** The incident that the leases name: the one of the current epoch. */
    UUID incidentId() {
        return UUID.fromString(incident);
    }

    /** The sequence of the control log entry that leases state. Every change of state moves it on. */
    long headSequence() {
        return headSequence;
    }

    /** Moves the head forward, as the control log of a deployment does; it never goes back. */
    synchronized void headSequenceAtLeast(long sequence) {
        headSequence = Math.max(headSequence, sequence);
    }

    String phase() {
        return phase;
    }

    /** Starts an incident: a new epoch, fenced. Intake closes with it. */
    synchronized void incident() {
        epoch++;
        headSequence++;
        incident = UUID.randomUUID().toString();
        phase = "FENCING";
        intake = false;
    }

    synchronized void advance(String next) {
        phase = next;
        headSequence++;
    }

    /** The two authorities approve and the epoch opens: the owners first, intake still closed. */
    synchronized void reopenWithIntakeClosed() {
        if (phase.equals("OPEN") && openedEpoch == epoch) {
            // An epoch is opened once: another opening would be another authorization for it.
            return;
        }
        opening = openingFor(epoch, incident);
        headSequence++;
        openedEpoch = epoch;
        phase = "OPEN";
        intake = false;
    }

    /** The control plane opens intake last, once the owners report an open gate. */
    synchronized void openIntake() {
        intake = true;
    }

    /** The epoch opens and, with it, intake. */
    synchronized void reopen() {
        reopenWithIntakeClosed();
        intake = true;
    }

    synchronized void closeIntake() {
        intake = false;
    }

    synchronized void reachable(boolean value) {
        reachable = value;
    }

    /** Leases are signed with a key that no service is configured to trust. */
    synchronized void signWithUntrustedKey(boolean value) {
        signer = value ? keys() : stateKey;
    }

    synchronized void sendOpenStateWithoutProof(boolean value) {
        withProof = !value;
    }

    synchronized void ttl(long millis) {
        ttlMillis = millis;
    }

    /**
     * Test only: answers every lease request this long after it was recorded, as a control plane that is slow does.
     * What a service reported is visible at once, and the lease that it asked for only after the delay. Keep it below
     * the request timeout of the services (1 s), or the service sees no answer at all.
     */
    void delayLeaseAnswers(java.time.Duration delay) {
        leaseAnswerDelayMillis = delay.toMillis();
    }

    /** The statements that services handed to the evidence endpoint, in order. */
    List<byte[]> evidenceStatements() {
        return List.copyOf(evidence);
    }

    void clearEvidence() {
        evidence.clear();
    }

    /** What the evidence endpoint answers; anything but 200 refuses the statement. */
    void answerEvidenceWith(int status) {
        evidenceStatus = status;
    }

    /** What the ticket endpoint answers; anything but 200 issues no ticket. */
    void answerTicketsWith(int status) {
        ticketStatus = status;
    }

    /** The scope of every ticket that was asked, in order. */
    List<String> ticketRequests() {
        return List.copyOf(ticketRequests);
    }

    Report reported(String service) {
        return reports.get(service);
    }

    // ---- The answer ----

    private static String second(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private Opening openingFor(long forEpoch, String forIncident) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        List<CanonicalStatement.Field> trust = new ArrayList<>();
        trust.add(new CanonicalStatement.Field("environment", ENVIRONMENT));
        trust.add(new CanonicalStatement.Field("deployment", DEPLOYMENT));
        trust.add(new CanonicalStatement.Field("version", "1"));
        trust.add(new CanonicalStatement.Field("previous-digest", "0".repeat(64)));
        block(trust, "alice", "subject-a", "TECHNICAL", "key-a", alice, now);
        block(trust, "bob", "subject-b", "FINANCIAL", "key-b", bob, now);
        byte[] trustBytes = new CanonicalStatement(RecoveryTrust.TYPE, trust).bytes();
        ReopeningVerifier.Approval technical =
                approval("TECHNICAL", "alice", "subject-a", "key-a", alice, forEpoch, forIncident, now);
        ReopeningVerifier.Approval financial =
                approval("FINANCIAL", "bob", "subject-b", "key-b", bob, forEpoch, forIncident, now);
        String authorization = ReopeningVerifier.digestOf(List.of(
                Digests.sha256Hex(Base64.getDecoder().decode(technical.statement())),
                Digests.sha256Hex(Base64.getDecoder().decode(financial.statement()))));
        return new Opening(trustBytes, List.of(technical, financial), authorization, now);
    }

    private static void block(
            List<CanonicalStatement.Field> fields,
            String principal,
            String subject,
            String role,
            String keyId,
            KeyPair key,
            Instant now) {
        fields.add(new CanonicalStatement.Field("principal", principal));
        fields.add(new CanonicalStatement.Field("subject", subject));
        fields.add(new CanonicalStatement.Field("role", role));
        fields.add(new CanonicalStatement.Field("key-id", keyId));
        fields.add(new CanonicalStatement.Field("key-version", "1"));
        fields.add(new CanonicalStatement.Field(
                "public-key",
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(key.getPublic().getEncoded())));
        fields.add(new CanonicalStatement.Field("not-before", second(now.minus(1, ChronoUnit.DAYS))));
        fields.add(new CanonicalStatement.Field("not-after", second(now.plus(1, ChronoUnit.DAYS))));
    }

    private static ReopeningVerifier.Approval approval(
            String role,
            String principal,
            String subject,
            String keyId,
            KeyPair key,
            long forEpoch,
            String forIncident,
            Instant now) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("environment", ENVIRONMENT);
        fields.put("deployment", DEPLOYMENT);
        fields.put("action", "REOPEN");
        fields.put("incident", forIncident);
        fields.put("epoch", Long.toString(forEpoch));
        fields.put("checkpoint-sequence", "0");
        fields.put("checkpoint-digest", "-");
        fields.put("evidence-digest", "d".repeat(64));
        fields.put("control-head", "9:" + "c".repeat(64));
        fields.put("role", role);
        fields.put("principal", principal);
        fields.put("subject", subject);
        fields.put("key-id", keyId);
        fields.put("key-version", "1");
        fields.put("trust-version", "1");
        fields.put("nonce", Digests.sha256Hex(UUID.randomUUID().toString()).substring(0, 32));
        fields.put("issued-at", second(now.minusSeconds(60)));
        fields.put("expires-at", second(now.plusSeconds(3600)));
        List<CanonicalStatement.Field> list = new ArrayList<>();
        fields.forEach((name, value) -> list.add(new CanonicalStatement.Field(name, value)));
        byte[] bytes = new CanonicalStatement(RecoveryApproval.TYPE, list).bytes();
        return new ReopeningVerifier.Approval(Base64.getEncoder().encodeToString(bytes), sign(key, bytes));
    }

    private void lease(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!reachable) {
                respond(exchange, 503, "{\"code\":\"RECOVERY_FENCE_UNAVAILABLE\"}");
                return;
            }
            JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String service = request.get("service").asString();
            reports.put(
                    service,
                    new Report(
                            request.get("gateEpoch").longValue(),
                            request.get("gatePhase").asString(),
                            request.get("watermark").longValue()));
            long delay = leaseAnswerDelayMillis;
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            respond(exchange, 200, answer(service, request.get("challenge").asString()));
        }
    }

    /** The ticket of a run: one more than the last of the incident and scope, as the real endpoint numbers them. */
    private void ticket(HttpExchange exchange, JsonNode request) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String incidentOfPath =
                path.substring("/v1/recovery-control/incidents/".length(), path.length() - "/runs".length());
        String scope =
                request.get("tenantId").asString() + "." + request.get("bookId").asString();
        int status = ticketStatus;
        if (status != 200) {
            respond(
                    exchange,
                    status,
                    status < 500 ? "{\"code\":\"TICKET_REFUSED\",\"message\":\"refused\",\"retryable\":false}" : "{}");
            return;
        }
        ticketRequests.add(scope);
        long sequence = tickets.merge(incidentOfPath + "/" + scope, 1L, Long::sum);
        respond(
                exchange,
                200,
                "{\"incidentId\":\"" + incidentOfPath + "\",\"scope\":\"" + scope + "\",\"runSequence\":" + sequence
                        + "}");
    }

    private void evidence(HttpExchange exchange) throws IOException {
        try (exchange) {
            JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            if (exchange.getRequestURI().getPath().endsWith("/runs")) {
                ticket(exchange, request);
                return;
            }
            int status = evidenceStatus;
            String body = status >= 400 && status < 500
                    ? "{\"code\":\"EVIDENCE_REFUSED\",\"message\":\"refused\",\"retryable\":false}"
                    : "{}";
            if (status == 200) {
                byte[] statement =
                        Base64.getDecoder().decode(request.get("statement").asString());
                evidence.add(statement);
                // The receipt of the real endpoint: the digest of exactly the statement that was kept.
                body = "{\"kind\":\"STATEMENT\",\"key\":\"-\",\"digest\":\"" + Digests.sha256Hex(statement)
                        + "\",\"phase\":\"" + phase + "\"}";
            }
            respond(exchange, status, body);
        }
    }

    private synchronized String answer(String service, String challenge) {
        boolean open = phase.equals("OPEN");
        Opening current = opening;
        LeaseStatement statement = new LeaseStatement(
                ENVIRONMENT,
                DEPLOYMENT,
                service,
                challenge,
                Instant.now().truncatedTo(ChronoUnit.MILLIS).toString(),
                ttlMillis,
                epoch,
                phase,
                intake,
                incident,
                0,
                headSequence + ":" + "c".repeat(64),
                1,
                open ? current.authorization() : "-",
                open ? second(current.at()) : "-",
                open ? 7 : 0,
                epoch,
                0);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("statement", Base64.getEncoder().encodeToString(statement.bytes()));
        body.put("signature", sign(signer, statement.bytes()));
        if (open && withProof) {
            Map<String, Object> trust = new LinkedHashMap<>();
            trust.put("document", Base64.getEncoder().encodeToString(current.trust()));
            trust.put("technicalRootKey", publicKey(technicalRoot));
            trust.put("technicalSignature", sign(technicalRoot, current.trust()));
            trust.put("financialRootKey", publicKey(financialRoot));
            trust.put("financialSignature", sign(financialRoot, current.trust()));
            Map<String, Object> reopening = new LinkedHashMap<>();
            reopening.put("trustDocument", trust);
            reopening.put(
                    "approvals",
                    current.approvals().stream()
                            .map(approval ->
                                    Map.of("statement", approval.statement(), "signature", approval.signature()))
                            .toList());
            body.put("reopening", reopening);
        }
        return JSON.writeValueAsString(body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
