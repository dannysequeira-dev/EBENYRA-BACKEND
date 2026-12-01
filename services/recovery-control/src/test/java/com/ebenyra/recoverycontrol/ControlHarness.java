package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.TrustFixtures.block;
import static com.ebenyra.recoverycontrol.TrustFixtures.document;
import static com.ebenyra.recoverycontrol.TrustFixtures.signed;
import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One control plane on a database of its own, with roots and authority keys generated for the run,
 * and the HTTP and SQL access that the tests use.
 */
final class ControlHarness implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    final Signer technicalRoot = signer();
    final Signer financialRoot = signer();
    final Signer technicalKey = signer();
    final Signer financialKey = signer();
    final Block alice = block("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", 1, technicalKey);
    final Block bob = block("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", 1, financialKey);

    private final String database;
    private final Supplier<SpringApplicationBuilder> builder;
    private final String[] settings;
    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private ConfigurableApplicationContext service;

    ControlHarness(String database, Supplier<SpringApplicationBuilder> builder, String... settings) {
        this.database = ControlCluster.fresh(database);
        this.builder = builder;
        this.settings = settings.clone();
        start();
    }

    ControlHarness(String database, String... settings) {
        this(database, RecoveryControlApplication::builder, settings);
    }

    private void start() {
        service = ControlCluster.start(
                builder.get(), database, "sandbox", technicalRoot.fingerprint(), financialRoot.fingerprint(), settings);
    }

    /** As after a crash: nothing survives but the database. */
    void restart() {
        service.close();
        start();
    }

    <T> T bean(Class<T> type) {
        return service.getBean(type);
    }

    @Override
    public void close() {
        service.close();
        http.close();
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

    /**
     * Writes the head through one whole recovery along the phase graph. It stands for a completed and
     * authorized recovery where a test only needs an open environment.
     */
    void openBySql() {
        moveHead("phase = 'FENCING', epoch = epoch + 1, intake = false");
        for (String phase :
                List.of("FENCED", "RESTORING", "REASSERTING", "RECONCILING", "AWAITING_AUTHORIZATION", "OPEN")) {
            moveHead("phase = '" + phase + "'");
        }
    }
}
