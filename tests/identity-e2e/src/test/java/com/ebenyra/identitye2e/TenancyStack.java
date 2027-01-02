package com.ebenyra.identitye2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.tenancypolicy.TenancyPolicyApplication;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * S01 against the real PostgreSQL of the test cluster, driven over HTTP with the runtime role. One instance serves the
 * whole test JVM; every test takes a tenant and book of its own out of the scopes of the credentials.
 */
final class TenancyStack {

    // Synthetic, local-only credentials.
    static final String ORGANIZER = "synthetic-organizer-token";
    static final String APPROVER = "synthetic-approver-token";
    static final String OUTSIDER = "synthetic-outsider-token";
    static final String OUTSIDE_APPROVER = "synthetic-outsider-approver-token";
    static final String READER = "synthetic-directory-token";

    static final String API = "/internal/v1/tenancy";
    static final String SERVICE = "tenancy_policy";

    static final List<String> WORKLOADS = List.of(
            "sports-catalog",
            "event-lifecycle",
            "market-catalog",
            "probability-model",
            "pricing-engine",
            "sports-feed-adapter",
            "trading-operations",
            "market-publication",
            "experience-query");

    private static final String DB_HOST = System.getenv().getOrDefault("EBENYRA_TEST_DB_HOST", "localhost");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.builder().build();

    record Response(int status, JsonNode body) {
        String code() {
            return body.path("code").asString("");
        }

        String text(String field) {
            return body.path(field).asString("");
        }
    }

    record Pair(UUID tenant, UUID book) {}

    /** Pairs that the organizer and the approver cover. */
    private static final List<Pair> PAIRS = pairs(200);

    /** Tenants with three books that the organizer and the approver cover. */
    private static final List<List<Pair>> GROUPS = groups(16);

    private static final Pair OUTSIDE = new Pair(UUID.randomUUID(), UUID.randomUUID());

    /** One tenant with two books that the organizer covers, and a credential that covers the second book only. */
    static final Pair TWIN_ONE = new Pair(UUID.randomUUID(), UUID.randomUUID());

    static final Pair TWIN_TWO = new Pair(TWIN_ONE.tenant(), UUID.randomUUID());

    static final String SIBLING = "synthetic-sibling-book-token";

    static final String GROUP_WRITER = "synthetic-second-writer-token";
    static final String GROUP_APPROVER = "synthetic-second-book-approver-token";

    private static TenancyStack instance;
    private static int next;
    private static int nextGroup;

    final ConfigurableApplicationContext service;

    private TenancyStack() {
        service = start(1);
        publishBaseline();
    }

    static synchronized TenancyStack shared() {
        if (instance == null) {
            instance = new TenancyStack();
        }
        Stubs.reset();
        return instance;
    }

    static synchronized Pair pair() {
        return PAIRS.get(next++);
    }

    /** A tenant with three books of its own. */
    static synchronized List<Pair> group() {
        return GROUPS.get(nextGroup++);
    }

    private static List<List<Pair>> groups(int count) {
        List<List<Pair>> groups = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID tenant = UUID.randomUUID();
            groups.add(List.of(
                    new Pair(tenant, UUID.randomUUID()),
                    new Pair(tenant, UUID.randomUUID()),
                    new Pair(tenant, UUID.randomUUID())));
        }
        return List.copyOf(groups);
    }

    static Pair outside() {
        return OUTSIDE;
    }

    private static List<Pair> pairs(int count) {
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            pairs.add(new Pair(UUID.randomUUID(), UUID.randomUUID()));
        }
        return List.copyOf(pairs);
    }

    private static final String PREPARATION = "tenancy:tenant.write,tenancy:org.write,tenancy:book.configure,"
            + "tenancy:book.activate,tenancy:book.rollout,tenancy:book.suspend,tenancy:domain.write,"
            + "tenancy:policy.write,tenancy:policy.read";

    private static final Map<String, Persons.Person> PERSONS = persons();

    private static Map<String, Persons.Person> persons() {
        List<Pair> covered = java.util.stream.Stream.of(
                        PAIRS.stream(),
                        GROUPS.stream().flatMap(List::stream),
                        java.util.stream.Stream.of(TWIN_ONE, TWIN_TWO))
                .flatMap(pairs -> pairs)
                .toList();
        List<Pair> seconds = GROUPS.stream().map(group -> group.get(1)).toList();
        return Map.of(
                ORGANIZER,
                person("sandbox-organizer", PREPARATION, true, covered),
                APPROVER,
                person("approver", "tenancy:change.approve,tenancy:policy.read", true, covered),
                OUTSIDER,
                person("outsider", PREPARATION, false, List.of(OUTSIDE)),
                OUTSIDE_APPROVER,
                person("outsider-approver", "tenancy:change.approve", false, List.of(OUTSIDE)),
                SIBLING,
                person(
                        "sibling",
                        "tenancy:org.write,tenancy:book.configure,tenancy:book.activate,tenancy:book.rollout,"
                                + "tenancy:book.suspend,tenancy:policy.write,tenancy:policy.read",
                        false,
                        List.of(TWIN_TWO)),
                GROUP_WRITER,
                person("second-writer", "tenancy:policy.write", false, seconds),
                GROUP_APPROVER,
                person("second-approver", "tenancy:change.approve", false, seconds));
    }

    private static Persons.Person person(String name, String permissions, boolean platform, List<Pair> pairs) {
        return new Persons.Person(name, java.util.Set.of(permissions.split(",")), platform, pairs);
    }

    static ConfigurableApplicationContext start(long floor, String... extra) {
        return start(Stubs.class, floor, extra);
    }

    /** With the stand-ins of the other services, or with {@code sources} that leave the real adapters. */
    static ConfigurableApplicationContext start(Class<?> sources, long floor, String... extra) {
        String scopes = PERSONS.get(ORGANIZER).pairs().stream()
                .map(pair -> pair.tenant() + "/" + pair.book())
                .collect(Collectors.joining(","));
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + jdbcUrl(),
                "--EBENYRA_DB_APP_PASSWORD=" + SERVICE + "-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=" + SERVICE + "-owner-synthetic",
                "--EBENYRA_SECURITY_EPOCH_FLOOR=" + floor,
                "--ebenyra.tenancy.monitor-delay=200ms",
                "--ebenyra.tenancy.domain-recheck-delay=1h",
                "--EBENYRA_CALLER_API_GATEWAY_SHA256=" + sha(Persons.GATEWAY),
                "--ebenyra.delegated-context.jwks-url=" + Persons.keySetUrl(),
                "--ebenyra.delegated-context.jwks-token=synthetic-unused-token"));
        caller(args, "directory-reader", READER, scopes, "tenancy:directory.read,tenancy:fence.read");
        // A repeated argument would be joined into a list, so an extra one replaces the usual one.
        for (String argument : extra) {
            String name = argument.substring(0, argument.indexOf('=') + 1);
            args.removeIf(usual -> usual.startsWith(name));
            args.add(argument);
        }
        return TenancyPolicyApplication.builder().sources(sources).run(args.toArray(String[]::new));
    }

    private static void caller(List<String> args, String name, String token, String scopes, String permissions) {
        String prefix = "--ebenyra.auth.callers." + name + ".";
        args.add(prefix + "token-sha256=" + sha(token));
        args.add(prefix + "scopes=" + scopes);
        args.add(prefix + "permissions=" + permissions);
    }

    /** The platform and jurisdiction policy that every book needs, published through the API. */
    private void publishBaseline() {
        Instant from = Instant.now().plusSeconds(17);
        Map<String, String> platform = new LinkedHashMap<>();
        platform.put("auth.sign-in-methods", "google,local");
        platform.put("auth.player-mfa-required", "false");
        platform.put("auth.step-up-required", "false");
        platform.put("auth.minimum-assurance", "AAL1");
        platform.put("session.max-idle-minutes", "30");
        platform.put("session.max-absolute-minutes", "720");
        platform.put("access.public-browsing", "true");
        platform.put("access.player-registration", "true");
        platform.put("product.sportsbook.available", "true");
        publish("PLATFORM", null, platform, from);
        publish(
                "JURISDICTION:AR",
                null,
                Map.of("protection.kyc-policy-ref", "kyc-ar-1", "protection.protection-policy-ref", "rg-ar-1"),
                from);
        waitUntil(from);
    }

    static void waitUntil(Instant instant) {
        try {
            long millis = instant.toEpochMilli() - Instant.now().toEpochMilli() + 500;
            if (millis > 0) {
                Thread.sleep(millis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Creates a version, submits it and approves it; returns its number. */
    int publish(String bundle, UUID tenant, Map<String, String> values, Instant from) {
        var version = ok(post(ORGANIZER, "/policies/" + bundle + "/versions", body(tenant, "values", values)));
        int number = Integer.parseInt(version.text("number"));
        approve(accepted(submit(bundle, tenant, number, from)));
        return number;
    }

    Response submit(String bundle, UUID tenant, int number, Instant from) {
        return post(
                ORGANIZER,
                "/policies/" + bundle + "/versions/" + number + "/submission",
                body(tenant, "effectiveFrom", from.toString()));
    }

    static String key() {
        return "key-" + UUID.randomUUID();
    }

    /** A command body with its key and reason; the entries are name/value pairs. */
    static Map<String, Object> body(UUID tenant, Object... entries) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (tenant != null) {
            body.put("tenantId", tenant);
        }
        body.put("idempotencyKey", key());
        body.put("reason", "synthetic test");
        for (int i = 0; i < entries.length; i += 2) {
            body.put((String) entries[i], entries[i + 1]);
        }
        return body;
    }

    Response decide(String token, Response requested, String decision) {
        return post(
                token,
                "/changes/" + requested.text("changeId") + "/decision",
                body(null, "digest", requested.text("digest"), "decision", decision));
    }

    Response approve(Response requested) {
        return ok(decide(APPROVER, requested, "APPROVE"));
    }

    Response post(String token, String path, Object body) {
        return post(service, token, path, body);
    }

    static Response post(ConfigurableApplicationContext app, String token, String path, Object body) {
        String text = body instanceof String raw ? raw : JSON.writeValueAsString(body);
        return send(
                HttpRequest.newBuilder(URI.create(url(app) + API + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(text)),
                token,
                text.getBytes(StandardCharsets.UTF_8));
    }

    Response get(String token, String path) {
        return get(service, token, path);
    }

    static Response get(ConfigurableApplicationContext app, String token, String path) {
        return send(HttpRequest.newBuilder(URI.create(url(app) + API + path)).GET(), token);
    }

    static String management(ConfigurableApplicationContext app, String path) {
        try {
            String port = app.getEnvironment().getProperty("local.management.port");
            return HTTP.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Response send(HttpRequest.Builder request, String token) {
        return send(request, token, new byte[0]);
    }

    private static Response send(HttpRequest.Builder request, String token, byte[] body) {
        Persons.Person person = token == null ? null : PERSONS.get(token);
        if (person != null) {
            HttpRequest built = request.copy().build();
            request.header(DelegatedContext.HEADER, Persons.context(person, built.method(), built.uri(), body));
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + (person == null ? token : Persons.GATEWAY));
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

    static Response accepted(Response response) {
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(202);
        return response;
    }

    static void refused(Response response, int status, String code) {
        assertThat(response.status() + " " + response.code())
                .as(String.valueOf(response.body()))
                .isEqualTo(status + " " + code);
    }

    static String url(ConfigurableApplicationContext app) {
        return "http://localhost:" + app.getEnvironment().getProperty("local.server.port");
    }

    static String sha(String token) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String jdbcUrl() {
        return "jdbc:postgresql://" + DB_HOST + ":5432/db_" + SERVICE;
    }

    static Connection connect(String role) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), SERVICE + "_" + role, SERVICE + "-" + role + "-synthetic");
    }

    /** The first column of the first row, as the owner of the database, which row-level security does not limit. */
    static String value(String sql, Object... parameters) {
        try (Connection connection = connect("owner");
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    static long count(String sql, Object... parameters) {
        return Long.parseLong(value(sql, parameters));
    }

    static void asOwner(String... statements) {
        try (Connection connection = connect("owner");
                Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(String.join("; ", statements), e);
        }
    }

    private static final String WRITTEN = Tables.TABLES.stream()
            .map(table -> "SELECT '" + table + "' AS t, count(*)::text || ':' || coalesce(md5(string_agg("
                    + "r::text, ',' ORDER BY r::text)), '') AS d FROM " + table + " r")
            .collect(Collectors.joining(
                    " UNION ALL ", "SELECT string_agg(t || '=' || d, ' ' ORDER BY t) " + "FROM (", ") x"));

    /** Every row of every table: a refused command leaves it as it was. */
    static String state() {
        return value(WRITTEN);
    }

    private static final class Tables {
        static final List<String> TABLES = List.of(
                "tenant",
                "operator",
                "book",
                "brand",
                "capital_pool",
                "realm_reference",
                "operator_assignment",
                "jurisdiction_binding",
                "book_product",
                "scope_rollout",
                "book_fence",
                "domain_binding",
                "policy_bundle",
                "policy_version",
                "policy_value",
                "policy_publication",
                "policy_live",
                "change_request",
                "change_decision",
                "audit_record",
                "command_receipt",
                "outbox_event",
                "directory_head",
                "directory_change");
    }

    /** A lock held by the test: the barrier that makes a race repeatable. */
    static final class Held implements AutoCloseable {
        private final Connection connection;

        Held(String lockingStatement) {
            try {
                connection = connect("owner");
                connection.setAutoCommit(false);
                try (Statement statement = connection.createStatement()) {
                    statement.execute(lockingStatement);
                }
            } catch (SQLException e) {
                throw new IllegalStateException(lockingStatement, e);
            }
        }

        @Override
        public void close() {
            try {
                connection.rollback();
                connection.close();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Waits until this many runtime sessions are waiting for a lock. */
    static void awaitBlocked(int sessions) {
        String waiting = """
                SELECT count(DISTINCT l.pid) FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid
                WHERE NOT l.granted AND a.datname = current_database() AND a.usename = 'tenancy_policy_app'""";
        long deadline = System.nanoTime() + 2_500_000_000L;
        while (count(waiting) < sessions) {
            assertThat(System.nanoTime()).as("sessions waiting for a lock").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    /** The tenant and its operator of a group, with the books of the given positions created. */
    List<Pair> organization(UUID operator, int... books) {
        List<Pair> group = group();
        UUID tenant = group.get(0).tenant();
        ok(post(ORGANIZER, "/tenants", body(null, "tenantId", tenant, "name", "Synthetic group")));
        ok(post(ORGANIZER, "/operators", body(tenant, "operatorId", operator, "name", "Operator")));
        for (int i : books) {
            ok(post(ORGANIZER, "/books", body(tenant, "bookId", group.get(i).book(), "name", "Book " + i)));
        }
        return group;
    }

    /** A prepared organization: tenant, operator and book, and the steps that lead to an activation. */
    final class Org {
        final Pair pair;
        final UUID tenant;
        final UUID book;
        final UUID operator;
        final UUID realm = UUID.randomUUID();

        /** A further book of a tenant and operator that exist. */
        Org(Pair pair, UUID operator) {
            this.pair = pair;
            this.tenant = pair.tenant();
            this.book = pair.book();
            this.operator = operator;
        }

        Org() {
            pair = pair();
            tenant = pair.tenant();
            book = pair.book();
            operator = UUID.randomUUID();
            ok(post(ORGANIZER, "/tenants", body(null, "tenantId", tenant, "name", "Synthetic")));
            ok(post(ORGANIZER, "/operators", body(tenant, "operatorId", operator, "name", "Operator")));
            ok(post(ORGANIZER, "/books", body(tenant, "bookId", book, "name", "Book")));
        }

        String path(String suffix) {
            return "/books/" + book + suffix;
        }

        long bookVersion() {
            return count("SELECT version FROM book WHERE id = ?", book);
        }

        long tenantVersion() {
            return count("SELECT version FROM tenant WHERE id = ?", tenant);
        }

        String bookState() {
            return value("SELECT state FROM book WHERE id = ?", book);
        }

        /** State and version of the publication fence. */
        String fence() {
            return value("SELECT state || ' ' || version FROM book_fence WHERE book_id = ?", book);
        }

        long fenceVersion() {
            return count("SELECT version FROM book_fence WHERE book_id = ?", book);
        }

        Response tenantState(String state) {
            return post(
                    ORGANIZER,
                    "/tenants/" + tenant + "/state",
                    body(null, "state", state, "expectedVersion", tenantVersion()));
        }

        Response requestOperator(UUID id) {
            return post(ORGANIZER, path("/operator"), body(tenant, "operatorId", id, "expectedVersion", bookVersion()));
        }

        Response requestJurisdiction(String code) {
            return post(
                    ORGANIZER,
                    path("/jurisdiction"),
                    body(tenant, "jurisdiction", code, "expectedVersion", bookVersion()));
        }

        Response requestProducts(Map<String, Boolean> products) {
            return post(
                    ORGANIZER, path("/products"), body(tenant, "products", products, "expectedVersion", bookVersion()));
        }

        Response requestRealm(UUID id) {
            return post(ORGANIZER, path("/realm"), body(tenant, "realmId", id, "expectedVersion", bookVersion()));
        }

        Response attest(List<String> workloads) {
            return post(
                    ORGANIZER,
                    path("/scope-rollouts"),
                    body(tenant, "configurationRevision", "rev-1", "servicesProbed", workloads));
        }

        Response requestActivation() {
            return post(ORGANIZER, path("/activation"), body(tenant, "expectedVersion", bookVersion()));
        }

        Response suspend() {
            return post(ORGANIZER, path("/suspension"), body(tenant));
        }

        /** Everything that an activation needs. */
        Org ready() {
            ok(tenantState("ACTIVE"));
            approve(accepted(requestOperator(operator)));
            approve(accepted(requestJurisdiction("AR")));
            approve(accepted(requestProducts(Map.of("sportsbook", true))));
            approve(accepted(requestRealm(realm)));
            ok(attest(WORKLOADS));
            return this;
        }

        Org active() {
            ready();
            approve(accepted(requestActivation()));
            return this;
        }
    }

    Org org() {
        return new Org();
    }
}
