package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.probabilitymodel.ProbabilityModelApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** S11 over HTTP against its own PostgreSQL database. */
class ProbabilityModelIT {

    private static final String WRITER = "synthetic-model-operations-token";
    private static final String READER = "synthetic-pricing-engine-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID BOOK = UUID.randomUUID();
    private static final UUID OTHER_BOOK = UUID.randomUUID();

    private static ConfigurableApplicationContext service;

    record Response(int status, JsonNode body) {
        String code() {
            return body.path("code").asString("");
        }
    }

    @BeforeAll
    static void start() {
        String scopes = TENANT + "/" + BOOK + "," + TENANT + "/" + OTHER_BOOK;
        service = ProbabilityModelApplication.builder()
                .run(
                        "--server.port=0",
                        "--management.server.port=0",
                        "--logging.level.root=WARN",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
                        "--EBENYRA_DB_URL=" + CatalogStack.jdbcUrl("probability_model"),
                        "--EBENYRA_DB_APP_PASSWORD=probability_model-app-synthetic",
                        "--EBENYRA_DB_OWNER_PASSWORD=probability_model-owner-synthetic",
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(WRITER),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha(READER),
                        "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-models-token"),
                        "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes);
    }

    @AfterAll
    static void stop() {
        service.close();
    }

    @Test
    void anApprovedVersionGivesItsExactProbabilitiesUntilItIsRetired() throws SQLException {
        UUID model = id(post(WRITER, "", command("name", "synthetic")), "modelId");
        Map<String, Object> version = version(0);
        Response added = post(WRITER, "/" + model + "/versions", version);
        assertThat(added.status()).as(added.body().toString()).isEqualTo(200);
        UUID versionId = UUID.fromString(added.body().get("versionId").asString());
        // A repeat answers the same and creates nothing; the key with another payload is refused.
        assertThat(post(WRITER, "/" + model + "/versions", version).body()).isEqualTo(added.body());
        Map<String, Object> altered = new LinkedHashMap<>(version);
        altered.put("source", "another");
        assertThat(post(WRITER, "/" + model + "/versions", altered).code()).isEqualTo("IDEMPOTENCY_CONFLICT");

        assertThat(snapshot(model, 7).code()).isEqualTo("INVALID_STATE");
        assertThat(step(model, "approve", 1).code()).isEqualTo("INVALID_STATE");
        assertThat(step(model, "validate", 1).status()).isEqualTo(200);
        assertThat(step(model, "approve", 1).code()).isEqualTo("REVISION_CONFLICT");
        assertThat(step(model, "approve", 2).status()).isEqualTo(200);

        Response snapshot = snapshot(model, 7);
        assertThat(snapshot.status()).isEqualTo(200);
        assertThat(snapshot.body().get("denominator").asString()).isEqualTo("1000000000000000");
        assertThat(snapshot.body().get("scenarios").get(0).get("weight").asString())
                .isEqualTo("333333333333333");
        assertThat(snapshot(model, 8).code()).isEqualTo("COVERAGE_MISMATCH");

        assertThat(step(model, "retire", 3).status()).isEqualTo(200);
        assertThat(snapshot(model, 7).code()).isEqualTo("MODEL_RETIRED");
        Response history = get(READER, "/" + model + "/versions/1/history?tenantId=" + TENANT + "&bookId=" + BOOK);
        assertThat(history.body().get("entries")).hasSize(4);
        try (var connection = CatalogStack.connect("probability_model", "owner");
                var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("SELECT string_agg(event_type, ',' ORDER BY sequence)"
                    + " FROM outbox_event WHERE aggregate_id = '" + versionId + "'")) {
                rows.next();
                assertThat(rows.getString(1)).isEqualTo("ModelVersionApproved,ModelVersionRetired");
            }
            // The content of a version and the history never change, whoever asks.
            for (String change : List.of(
                    "UPDATE model_version SET distribution = '{}' WHERE id = '" + versionId + "'",
                    "UPDATE model_version SET state = 'APPROVED', revision = revision + 1 WHERE id = '" + versionId
                            + "'",
                    "DELETE FROM model_history WHERE version_id = '" + versionId + "'")) {
                assertThatThrownBy(() -> statement.execute(change)).isInstanceOf(SQLException.class);
            }
        }
    }

    @Test
    void anotherBookAReaderAndAnUnknownCallerChangeAndSeeNothing() {
        UUID model = id(post(WRITER, "", command("name", "scoped")), "modelId");
        assertThat(post(WRITER, "/" + model + "/versions", version(0)).status()).isEqualTo(200);

        String path = "/" + model + "/versions/1?tenantId=" + TENANT + "&bookId=";
        assertThat(get(READER, path + BOOK).status()).isEqualTo(200);
        assertThat(get(READER, path + OTHER_BOOK).status()).isEqualTo(404);
        assertThat(get(READER, path + UUID.randomUUID()).status()).isEqualTo(403);
        assertThat(get("unknown", path + BOOK).status()).isEqualTo(401);
        assertThat(post(READER, "", command("name", "x")).status()).isEqualTo(403);
        assertThat(post(WRITER, "/" + model + "/versions", version(0)).code()).isEqualTo("VERSION_CONFLICT");
    }

    @Test
    void anIncompleteMassOrADecimalWeightIsRefusedAndNothingIsKept() {
        UUID model = id(post(WRITER, "", command("name", "refused")), "modelId");
        for (List<Map<String, Object>> scenarios : List.of(
                List.of(scenario(1, 0, "999999999999999")), List.of(scenario(1, 0, "0.5"), scenario(0, 0, "0.5")))) {
            Map<String, Object> version = version(0);
            version.put("scenarios", scenarios);
            assertThat(post(WRITER, "/" + model + "/versions", version).status())
                    .isEqualTo(400);
        }
        assertThat(get(READER, "/" + model + "/versions/1?tenantId=" + TENANT + "&bookId=" + BOOK)
                        .status())
                .isEqualTo(404);
    }

    private static Map<String, Object> command(Object... fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", TENANT);
        body.put("bookId", BOOK);
        body.put("idempotencyKey", UUID.randomUUID().toString());
        body.put("reason", "synthetic");
        for (int i = 0; i < fields.length; i += 2) {
            body.put((String) fields[i], fields[i + 1]);
        }
        return body;
    }

    private static Map<String, Object> scenario(int home, int away, String weight) {
        return Map.of("home", home, "away", away, "weight", weight);
    }

    private static Map<String, Object> version(int expectedLatestVersion) {
        Map<String, Object> coverage = Map.of(
                "sportId",
                UUID.randomUUID(),
                "eventId",
                UUID.randomUUID(),
                "eventRevision",
                7,
                "periodCode",
                "REGULATION",
                "statisticCode",
                "GOALS",
                "homeParticipantId",
                UUID.randomUUID(),
                "awayParticipantId",
                UUID.randomUUID(),
                "validUntil",
                Instant.now().plusSeconds(3_600).toString());
        return command(
                "expectedLatestVersion",
                expectedLatestVersion,
                "coverage",
                coverage,
                "denominator",
                "1000000000000000",
                "scenarios",
                List.of(
                        scenario(1, 0, "333333333333334"),
                        scenario(0, 1, "333333333333333"),
                        scenario(1, 1, "333333333333333")),
                "assumptions",
                "synthetic",
                "source",
                "test fixture");
    }

    private Response step(UUID model, String step, long expectedRevision) {
        return post(WRITER, "/" + model + "/versions/1/" + step, command("expectedRevision", expectedRevision));
    }

    private static Response snapshot(UUID model, long eventRevision) {
        return get(
                READER,
                "/" + model + "/versions/1/snapshot?tenantId=" + TENANT + "&bookId=" + BOOK + "&eventRevision="
                        + eventRevision);
    }

    private static UUID id(Response response, String field) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return UUID.fromString(response.body().get(field).asString());
    }

    private static Response post(String token, String path, Object body) {
        return send(request(token, path)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))));
    }

    private static Response get(String token, String path) {
        return send(request(token, path).GET());
    }

    private static HttpRequest.Builder request(String token, String path) {
        String port = service.getEnvironment().getProperty("local.server.port");
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/models" + path))
                .header("Authorization", "Bearer " + token);
    }

    private static Response send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), JSON.readTree(response.body()));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String sha(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
