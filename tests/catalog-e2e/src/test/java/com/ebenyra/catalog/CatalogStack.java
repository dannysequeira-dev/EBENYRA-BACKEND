package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.eventlifecycle.container.EventLifecycleApplication;
import com.ebenyra.marketcatalog.container.MarketCatalogApplication;
import com.ebenyra.sportscatalog.SportsCatalogApplication;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real services against the real PostgreSQL of the test cluster, driven over HTTP. Every test uses a tenant of
 * its own, so that no test depends on what another one left.
 */
final class CatalogStack implements AutoCloseable {

    // Synthetic, local-only credentials.
    static final String OPERATIONS = "synthetic-catalog-operations-token";
    static final String EVENTS = "synthetic-event-lifecycle-token";
    static final String MARKETS = "synthetic-market-catalog-token";
    static final String CARDS = "synthetic-experience-card-token";
    static final String PRICING = "synthetic-pricing-engine-token";
    static final String MARKET_READER = "synthetic-market-reader-token";
    static final String EVENT_READER = "synthetic-event-reader-token";

    private static final String DB_HOST = System.getenv().getOrDefault("EBENYRA_TEST_DB_HOST", "localhost");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.builder().build();

    record Response(int status, JsonNode body) {
        String code() {
            return body.path("code").asString("");
        }
    }

    final UUID tenant = UUID.randomUUID();
    final UUID book = UUID.randomUUID();
    /** A second tenant that the same credentials cover, to prove that data does not cross tenants. */
    final UUID otherTenant = UUID.randomUUID();

    final ConfigurableApplicationContext catalog;
    ConfigurableApplicationContext events;
    final ConfigurableApplicationContext markets;

    CatalogStack() {
        String scopes = tenant + "/" + book + "," + otherTenant + "/" + book;
        catalog = SportsCatalogApplication.builder()
                .run(arguments(
                        "sports_catalog",
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha(CARDS),
                        "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_EVENT_LIFECYCLE_SHA256=" + sha(EVENTS),
                        "--EBENYRA_CALLER_EVENT_LIFECYCLE_SCOPES=" + scopes,
                        "--EBENYRA_CALLER_MARKET_CATALOG_SHA256=" + sha(MARKETS),
                        "--EBENYRA_CALLER_MARKET_CATALOG_SCOPES=" + scopes));
        events = startEvents(url(catalog));
        markets = startMarkets(url(catalog), url(events));
    }

    /** A market catalog that reads its owners at the given addresses. */
    ConfigurableApplicationContext startMarkets(String catalogUrl, String eventsUrl, String... extra) {
        String scopes = tenant + "/" + book + "," + otherTenant + "/" + book;
        String[] base = arguments(
                "market_catalog",
                "--EBENYRA_CATALOG_URL=" + catalogUrl,
                "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha(PRICING),
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SHA256=" + sha("synthetic-publication-token"),
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SCOPES=" + scopes,
                "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + scopes,
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SHA256=" + sha("synthetic-feed-adapter-token"),
                "--EBENYRA_CALLER_SPORTS_FEED_ADAPTER_SCOPES=" + scopes,
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SHA256=" + sha("synthetic-trading-markets-token"),
                "--EBENYRA_CALLER_TRADING_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_CATALOG_TOKEN=" + MARKETS,
                "--EBENYRA_EVENTS_URL=" + eventsUrl,
                "--EBENYRA_EVENTS_TOKEN=" + MARKETS,
                // A caller of this test only, to prove that reading is not writing.
                "--ebenyra.auth.callers.reader.token-sha256=" + sha(MARKET_READER),
                "--ebenyra.auth.callers.reader.permissions=markets:read",
                "--ebenyra.auth.callers.reader.scopes=" + scopes,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes);
        return MarketCatalogApplication.builder()
                .run(java.util.stream.Stream.concat(java.util.Arrays.stream(base), java.util.Arrays.stream(extra))
                        .toArray(String[]::new));
    }

    /** An event lifecycle service that reads the catalog at the given address. */
    ConfigurableApplicationContext startEvents(String catalogUrl, String... extra) {
        String scopes = tenant + "/" + book + "," + otherTenant + "/" + book;
        String[] base = arguments(
                "event_lifecycle",
                // The test classpath holds the ORM of the catalog; this service does not ship it.
                "--spring.autoconfigure.exclude="
                        + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                        + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration",
                "--EBENYRA_CATALOG_URL=" + catalogUrl,
                "--EBENYRA_CATALOG_TOKEN=" + EVENTS,
                "--EBENYRA_CALLER_PRICING_ENGINE_SHA256=" + sha(PRICING),
                "--EBENYRA_CALLER_PRICING_ENGINE_SCOPES=" + scopes,
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SHA256=" + sha("synthetic-publication-token"),
                "--EBENYRA_CALLER_MARKET_PUBLICATION_SCOPES=" + scopes,
                // A caller of this test only, to prove that reading is not writing.
                "--ebenyra.auth.callers.reader.token-sha256=" + sha(EVENT_READER),
                "--ebenyra.auth.callers.reader.permissions=events:read",
                "--ebenyra.auth.callers.reader.scopes=" + scopes,
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                "--EBENYRA_CALLER_EXPERIENCE_SHA256=" + sha(CARDS),
                "--EBENYRA_CALLER_EXPERIENCE_SCOPES=" + scopes,
                "--EBENYRA_CALLER_MARKET_CATALOG_SHA256=" + sha(MARKETS),
                "--EBENYRA_CALLER_MARKET_CATALOG_SCOPES=" + scopes);
        return EventLifecycleApplication.builder()
                .run(java.util.stream.Stream.concat(java.util.Arrays.stream(base), java.util.Arrays.stream(extra))
                        .toArray(String[]::new));
    }

    void restartEvents() {
        events.close();
        events = startEvents(url(catalog));
    }

    static String[] arguments(String service, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + jdbcUrl(service),
                "--EBENYRA_DB_APP_PASSWORD=" + service + "-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=" + service + "-owner-synthetic"));
        args.addAll(List.of(extra));
        return args.toArray(String[]::new);
    }

    @Override
    public void close() {
        markets.close();
        events.close();
        catalog.close();
    }

    static String url(ConfigurableApplicationContext service) {
        return "http://localhost:" + service.getEnvironment().getProperty("local.server.port");
    }

    static String sha(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String key() {
        return "key-" + UUID.randomUUID();
    }

    /** A command body with its scope, key and reason; the entries are name/value pairs. */
    Map<String, Object> command(Object... entries) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenant);
        body.put("bookId", book);
        body.put("idempotencyKey", key());
        body.put("reason", "synthetic test");
        for (int i = 0; i < entries.length; i += 2) {
            body.put((String) entries[i], entries[i + 1]);
        }
        return body;
    }

    String scopeQuery() {
        return "?tenantId=" + tenant + "&bookId=" + book;
    }

    static Response post(ConfigurableApplicationContext service, String token, String path, Object body) {
        return send(
                HttpRequest.newBuilder(URI.create(url(service) + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                body instanceof String raw ? raw : JSON.writeValueAsString(body))),
                token);
    }

    static Response get(ConfigurableApplicationContext service, String token, String path) {
        return send(HttpRequest.newBuilder(URI.create(url(service) + path)).GET(), token);
    }

    private static Response send(HttpRequest.Builder request, String token) {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), JSON.readTree(response.body()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static Response ok(Response response) {
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(200);
        return response;
    }

    static String jdbcUrl(String service) {
        return "jdbc:postgresql://" + DB_HOST + ":5432/db_" + service;
    }

    static Connection connect(String service, String role) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(service), service + "_" + role, service + "-" + role + "-synthetic");
    }

    /** A count or value read as the owner of the database. */
    static long count(String service, String sql, Object... parameters) {
        try (Connection connection = connect(service, "owner");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    static void asOwner(String service, String sql) {
        try (Connection connection = connect(service, "owner");
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }
}
