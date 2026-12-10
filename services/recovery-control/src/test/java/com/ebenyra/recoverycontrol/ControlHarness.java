package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.TrustFixtures.block;
import static com.ebenyra.recoverycontrol.TrustFixtures.document;
import static com.ebenyra.recoverycontrol.TrustFixtures.signed;
import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One control plane on a database of its own, with roots, authority keys and a state key generated
 * for the run, a clock that tests can move, and the HTTP and SQL access that they use.
 */
final class ControlHarness implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What differs between harnesses. */
    record Options(boolean stateKey, boolean deadlineWorker, List<String> settings) {

        static final Options DEFAULT = new Options(true, false, List.of());

        Options {
            settings = List.copyOf(settings);
        }
    }

    final Signer technicalRoot = signer();
    final Signer financialRoot = signer();
    final Signer technicalKey = signer();
    final Signer financialKey = signer();
    final Block alice = current(block("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", 1, technicalKey));
    final Block bob = current(block("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", 1, financialKey));
    final MutableClock clock = new MutableClock();

    private final String database;
    private Options options;
    private final Path stateKeyFile;
    private final String statePublicKey;
    private final KeyPair stateKeys;
    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private ConfigurableApplicationContext service;

    ControlHarness(String database) {
        this(database, Options.DEFAULT);
    }

    ControlHarness(String database, Options options) {
        this.database = ControlCluster.fresh(database);
        this.options = options;
        try {
            KeyPair state = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            this.stateKeys = state;
            this.statePublicKey =
                    Base64.getEncoder().encodeToString(state.getPublic().getEncoded());
            // Created for this run and deleted with it, as a sandbox supplies its state key.
            this.stateKeyFile = Files.createTempFile("it-state-key", ".der");
            Files.write(stateKeyFile, state.getPrivate().getEncoded());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        start();
    }

    private void start() {
        List<String> settings = new ArrayList<>(options.settings());
        settings.add("--EBENYRA_RECOVERY_DEADLINE_WORKER_ENABLED=" + options.deadlineWorker());
        if (options.stateKey()) {
            settings.add("--EBENYRA_RECOVERY_STATE_KEY_FILE=" + stateKeyFile);
        }
        ApplicationContextInitializer<GenericApplicationContext> testClock = context -> context.registerBean(
                "testControlClock", ControlClock.class, () -> clock, definition -> definition.setPrimary(true));
        SpringApplicationBuilder builder = RecoveryControlApplication.builder().initializers(testClock);
        service = ControlCluster.start(
                builder,
                database,
                "sandbox",
                technicalRoot.fingerprint(),
                financialRoot.fingerprint(),
                settings.toArray(String[]::new));
    }

    /** Valid from yesterday for a year, whenever the test runs. */
    static Block current(Block block) {
        Instant now = Instant.now();
        return block.withValidity(
                AuthorizationFixtures.second(now.minus(Duration.ofDays(1))),
                AuthorizationFixtures.second(now.plus(Duration.ofDays(365))));
    }

    void restart(Options changed) {
        service.close();
        options = changed;
        start();
    }

    /** As after a crash: nothing survives but the database. */
    void restart() {
        service.close();
        start();
    }

    <T> T bean(Class<T> type) {
        return service.getBean(type);
    }

    String statePublicKey() {
        return statePublicKey;
    }

    /** What the state key would sign, for a test that needs a statement only it could have signed. */
    String stateKey(byte[] bytes) {
        try {
            java.security.Signature signer = java.security.Signature.getInstance("Ed25519");
            signer.initSign(stateKeys.getPrivate());
            signer.update(bytes);
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        service.close();
        http.close();
        try {
            Files.deleteIfExists(stateKeyFile);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    record Answer(int status, JsonNode body) {
        String text(String field) {
            assertThat(body.get(field)).as("%s in %s", field, body).isNotNull();
            return body.get(field).asString();
        }

        long number(String field) {
            assertThat(body.get(field)).as("%s in %s", field, body).isNotNull();
            return body.get(field).longValue();
        }

        Answer ok() {
            assertThat(status).as(String.valueOf(body)).isEqualTo(200);
            return this;
        }

        void refused(int expected, String code) {
            assertThat(status).as(String.valueOf(body)).isEqualTo(expected);
            assertThat(text("code")).isEqualTo(code);
        }
    }

    static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    static String utf8(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    Answer post(String token, String path, Object body) {
        return send(
                token,
                path,
                HttpRequest.newBuilder()
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
    }

    Answer get(String token, String path) {
        return send(token, path, HttpRequest.newBuilder().GET());
    }

    private Answer send(String token, String path, HttpRequest.Builder request) {
        request.uri(URI.create("http://127.0.0.1:"
                + service.getEnvironment().getProperty("local.server.port")
                + "/v1/recovery-control" + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), JSON.readTree(response.body()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** The first trust document, which also creates the control head. */
    void registerTrust() {
        byte[] first = document(1, TrustDocument.NO_PREVIOUS, List.of(alice, bob));
        post(ControlCluster.TRUST_OPERATOR, "/trust-documents", signed(first, technicalRoot, financialRoot))
                .ok();
    }

    /** The successor of the newest trust document, signed by both roots. */
    Answer succeedTrust(List<Block> blocks) {
        String[] newest = value("SELECT concat(version, ' ', digest) FROM trust_document ORDER BY version DESC LIMIT 1")
                .split(" ");
        byte[] next = document(Integer.parseInt(newest[0]) + 1, newest[1], blocks);
        return post(ControlCluster.TRUST_OPERATOR, "/trust-documents", signed(next, technicalRoot, financialRoot));
    }

    List<String> rows(String sql) {
        try (Connection connection = ControlCluster.connect(database, "control_app");
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) {
                rows.add(result.getString(1));
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    String value(String sql) {
        return rows(sql).getFirst();
    }

    /** Runs the statements in one committed transaction. */
    void execute(String role, String... statements) {
        try (Connection connection = ControlCluster.connect(database, role)) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
            }
            connection.commit();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One legal change of the head, as the runtime role, with a log entry of its own. */
    void moveHead(String assignments) {
        execute(
                "control_app",
                "INSERT INTO control_log (kind, body, actor) VALUES ('TEST', 'x'::bytea, 'test')",
                "UPDATE control_head SET " + assignments + ", log_seq = (SELECT max(seq) FROM control_log)");
    }

    /** A new incident and its epoch, as an initiation writes them. */
    void fenceBySql() {
        execute(
                "control_app",
                "INSERT INTO control_log (kind, body, actor) VALUES ('TEST', 'x'::bytea, 'test')",
                "WITH fenced AS (INSERT INTO recovery_incident (incident_id, epoch, reason, initiated_by)"
                        + " SELECT gen_random_uuid(), epoch + 1, 'test', 'test' FROM control_head"
                        + " RETURNING incident_id) UPDATE control_head SET phase = 'FENCING', epoch = epoch + 1,"
                        + " intake = false, incident_id = (SELECT incident_id FROM fenced),"
                        + " log_seq = (SELECT max(seq) FROM control_log)");
    }

    /**
     * Writes the head through one whole recovery along the phase graph. It stands for a completed and
     * authorized recovery where a test only needs an open environment.
     */
    void openBySql() {
        fenceBySql();
        for (String phase : List.of("FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION")) {
            moveHead("phase = '" + phase + "'");
        }
        // The database opens only by consuming one approval of each role, which here are bare rows.
        execute(
                "control_app",
                "INSERT INTO control_log (kind, body, actor) VALUES ('TEST', 'x'::bytea, 'test')",
                bareApproval("TECHNICAL"),
                bareApproval("FINANCIAL"),
                "UPDATE approval SET state = 'CONSUMED' WHERE state = 'PENDING'",
                "UPDATE control_head SET phase = 'OPEN', log_seq = (SELECT max(seq) FROM control_log)");
    }

    private static String bareApproval(String role) {
        return "INSERT INTO approval (approval_id, incident_id, role, principal_id, key_id, key_version, nonce,"
                + " statement, signature, statement_digest, evidence_digest, expires_at, state, log_seq)"
                + " SELECT gen_random_uuid(), incident_id, '" + role + "', 'bare-" + role + "', 'k', 1,"
                + " md5(gen_random_uuid()::text), 'x'::bytea, 'x'::bytea, repeat('0', 64), repeat('0', 64), now(),"
                + " 'PENDING', 1 FROM control_head";
    }
}
