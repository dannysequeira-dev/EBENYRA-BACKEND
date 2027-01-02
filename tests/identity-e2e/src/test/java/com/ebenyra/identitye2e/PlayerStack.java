package com.ebenyra.identitye2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.identity.domain.ScopeKind;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.playeraccount.PlayerAccountApplication;
import com.ebenyra.playeraccount.config.HumanRoutes;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;

/**
 * S03 against the real PostgreSQL of the test cluster, driven over HTTP with the runtime role. S01 and S02 are one
 * stand-in server that the real adapters call; contexts are signed as S02 would sign them; S05 is a process of its own.
 */
final class PlayerStack {

    static final String API = "/internal/v1/player-accounts";
    static final String S02 = "synthetic-players-identity-token";
    static final String ELIGIBILITY = "synthetic-eligibility-token";
    static final String FACTS = "synthetic-player-facts-token";
    static final String TERMS = "sandbox-1";

    private static final String DB_HOST = System.getenv().getOrDefault("EBENYRA_TEST_DB_HOST", "localhost");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** Books of the scopes of the eligibility credential. */
    private static final List<TenancyStack.Pair> COVERED = covered();

    private static List<TenancyStack.Pair> covered() {
        List<TenancyStack.Pair> pairs = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            UUID tenant = UUID.randomUUID();
            for (int book = 0; book < 3; book++) {
                pairs.add(new TenancyStack.Pair(tenant, UUID.randomUUID()));
            }
        }
        return List.copyOf(pairs);
    }

    private static int tenants;

    /** A tenant with three active books of one realm. */
    record Group(UUID tenant, UUID realm, List<UUID> books) {
        UUID a() {
            return books.get(0);
        }

        UUID b() {
            return books.get(1);
        }

        UUID c() {
            return books.get(2);
        }
    }

    /** S01 and S02 as far as S03 asks them. */
    static final class Peers {
        final Map<String, Map<String, String>> books = new ConcurrentHashMap<>();
        volatile String standing = "AUTHORIZED";
        /** A permission that the author of a change no longer holds. */
        volatile String lacking = "";

        volatile boolean identityDown;
        volatile boolean tenancyDown;
        volatile String chain = "{\"epoch\":1,\"number\":0,\"digest\":\"\",\"digestAt\":\"\"}";
        volatile String facts = "{\"epoch\":1,\"nextAfter\":0,\"facts\":[]}";
        private final HttpServer server = IdentityStack.serve(this::answer);

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void answer(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/internal/v1/tenancy/directory/books/")) {
                Map<String, String> record = books.get(path.substring(path.lastIndexOf('/') + 1));
                if (tenancyDown || record == null) {
                    IdentityStack.reply(exchange, tenancyDown ? 503 : 404, "{}");
                } else {
                    IdentityStack.reply(exchange, 200, TenancyStack.JSON.writeValueAsString(Map.of("record", record)));
                }
                return;
            }
            if (identityDown) {
                IdentityStack.reply(exchange, 503, "{}");
            } else if (path.endsWith("/standing-authority")) {
                String question = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String status = !lacking.isEmpty() && question.contains('"' + lacking + '"') ? "DENIED" : standing;
                IdentityStack.reply(
                        exchange, 200, "{\"decisionId\":\"" + UUID.randomUUID() + "\",\"status\":\"" + status + "\"}");
            } else if (path.endsWith("/security-chain")) {
                IdentityStack.reply(exchange, 200, chain);
            } else if (path.endsWith("/player-security-facts")) {
                IdentityStack.reply(exchange, 200, facts);
            } else {
                IdentityStack.reply(exchange, 404, "{}");
            }
        }
    }

    static final Peers PEERS = new Peers();

    /** Every SQL statement that the service prepares, while a test records. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Recorded {
        @Bean
        static BeanPostProcessor statementRecorder() {
            return Stubs.statementRecorder();
        }
    }

    /** The synthetic S05, started once. */
    static final class Authority {
        private static Authority instance;
        final String url;
        private final Process process;

        private Authority() {
            try {
                Path source = Path.of(PlayerStack.class
                        .getResource("/SyntheticAuthority.java")
                        .toURI());
                process = new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java")
                                        .toString(),
                                "-Xmx64m",
                                source.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
                var out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                String line = out.readLine();
                // The launcher of the child may report its options first.
                while (line != null && !line.matches("\\d+")) {
                    line = out.readLine();
                }
                url = "http://127.0.0.1:" + line;
                Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
            } catch (IOException | URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }

        static synchronized Authority shared() {
            if (instance == null) {
                instance = new Authority();
            }
            return instance;
        }

        long pid() {
            return process.pid();
        }

        void protect(UUID subject) {
            try {
                HTTP.send(
                        HttpRequest.newBuilder(URI.create(url + "/protections/" + subject))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static PlayerStack instance;

    final ConfigurableApplicationContext service;

    private PlayerStack() {
        service = start(1);
    }

    static synchronized PlayerStack shared() {
        if (instance == null) {
            instance = new PlayerStack();
        }
        PEERS.standing = "AUTHORIZED";
        PEERS.lacking = "";
        PEERS.identityDown = false;
        PEERS.tenancyDown = false;
        return instance;
    }

    static ConfigurableApplicationContext start(long floor, String... extra) {
        String scopes = String.join(
                ",",
                COVERED.stream().map(pair -> pair.tenant() + "/" + pair.book()).toList());
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + jdbcUrl(),
                "--EBENYRA_DB_APP_PASSWORD=player_account-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=player_account-owner-synthetic",
                "--EBENYRA_SECURITY_EPOCH_FLOOR=" + floor,
                "--EBENYRA_IDENTITY_URL=" + PEERS.url(),
                "--EBENYRA_IDENTITY_TOKEN=synthetic-unused-token",
                "--EBENYRA_TENANCY_URL=" + PEERS.url(),
                "--EBENYRA_TENANCY_TOKEN=synthetic-unused-token",
                "--EBENYRA_ELIGIBILITY_S05_URL=" + Authority.shared().url,
                "--EBENYRA_PROFILE_KEY_1=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--ebenyra.players.reveals-per-hour=3",
                "--ebenyra.players.identity-poll-delay=200ms",
                "--ebenyra.players.monitor-delay=200ms",
                "--EBENYRA_CALLER_EDGE_SHA256=" + TenancyStack.sha(Persons.GATEWAY),
                "--EBENYRA_CALLER_IDENTITY_SHA256=" + TenancyStack.sha(S02),
                "--ebenyra.auth.callers.eligibility.token-sha256=" + TenancyStack.sha(ELIGIBILITY),
                "--ebenyra.auth.callers.eligibility.permissions=players:eligibility.read",
                "--ebenyra.auth.callers.eligibility.scopes=" + scopes,
                "--ebenyra.auth.callers.reader.token-sha256=" + TenancyStack.sha(FACTS),
                "--ebenyra.auth.callers.reader.permissions=players:facts.read",
                "--ebenyra.delegated-context.jwks-url=" + Persons.keySetUrl(),
                "--ebenyra.delegated-context.jwks-token=synthetic-unused-token"));
        for (String argument : extra) {
            String name = argument.substring(0, argument.indexOf('=') + 1);
            args.removeIf(usual -> usual.startsWith(name));
            args.add(argument);
        }
        return PlayerAccountApplication.builder().sources(Recorded.class).run(args.toArray(String[]::new));
    }

    /** A tenant of its own with three books that take players. */
    static synchronized Group group() {
        int first = tenants++ * 3;
        UUID tenant = COVERED.get(first).tenant();
        UUID realm = UUID.randomUUID();
        List<UUID> books = COVERED.subList(first, first + 3).stream()
                .map(TenancyStack.Pair::book)
                .toList();
        books.forEach(book -> publish(tenant, realm, book, "ACTIVE", "true"));
        return new Group(tenant, realm, books);
    }

    static void publish(UUID tenant, UUID realm, UUID book, String usableState, String registration) {
        Map<String, String> record = new LinkedHashMap<>();
        record.put("tenantId", tenant.toString());
        record.put("realmId", realm.toString());
        record.put("usableState", usableState);
        record.put("confirmed", "true");
        record.put("policy.value.access.player-registration", registration);
        PEERS.books.put(book.toString(), record);
    }

    /** Who a request is made for, as a context states it. */
    record Actor(String kind, String name, Set<String> permissions, UUID tenant, UUID book, UUID account) {

        Actor with(UUID other) {
            return new Actor(kind, name, permissions, tenant, book, other);
        }

        Actor without(String permission) {
            return new Actor(
                    kind,
                    name,
                    permissions.stream()
                            .filter(held -> !held.equals(permission))
                            .collect(java.util.stream.Collectors.toSet()),
                    tenant,
                    book,
                    account);
        }

        UUID subject() {
            return UUID.fromString(name);
        }
    }

    static final Set<String> SELF = Set.of(
            "account:self.read",
            "account:self.join",
            "account:self.update",
            "account:self.protect",
            "account:self.close");

    static Actor player(UUID tenant, UUID book, UUID subject) {
        return new Actor("PLAYER", subject.toString(), SELF, tenant, book, null);
    }

    static Actor staff(UUID tenant, UUID book, String... permissions) {
        return new Actor("STAFF", UUID.randomUUID().toString(), Set.of(permissions), tenant, book, null);
    }

    record Response(int status, JsonNode body) {
        String code() {
            return body.path("code").asString("");
        }

        String text(String field) {
            return body.path(field).asString("");
        }

        UUID id(String field) {
            return UUID.fromString(text(field));
        }
    }

    static Map<String, Object> body(Object... entries) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("idempotencyKey", "key-" + UUID.randomUUID());
        body.put("reason", "synthetic test");
        for (int i = 0; i < entries.length; i += 2) {
            body.put((String) entries[i], entries[i + 1]);
        }
        return body;
    }

    Response post(Actor actor, String path, Object body) {
        return send(service, actor, "POST", path, body);
    }

    Response get(Actor actor, String path) {
        return send(service, actor, "GET", path, null);
    }

    /** A player states no reason: a request with a field that a route does not know is refused. */
    private static Object spoken(Actor actor, Object body) {
        if (!"PLAYER".equals(actor.kind()) || !(body instanceof Map<?, ?> given)) {
            return body;
        }
        Map<Object, Object> stated = new LinkedHashMap<>(given);
        stated.remove("reason");
        return stated;
    }

    static Response send(ConfigurableApplicationContext app, Actor actor, String method, String path, Object body) {
        byte[] bytes = body == null
                ? new byte[0]
                : TenancyStack.JSON.writeValueAsString(spoken(actor, body)).getBytes(StandardCharsets.UTF_8);
        URI address = URI.create(TenancyStack.url(app) + API + path);
        return exchange(
                address, method, bytes, Persons.GATEWAY, context(actor, "player-account", method, address, bytes));
    }

    static Response workload(
            ConfigurableApplicationContext app, String token, String method, String path, Object body) {
        byte[] bytes = body == null
                ? new byte[0]
                : TenancyStack.JSON.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        return exchange(URI.create(TenancyStack.url(app) + API + path), method, bytes, token, null);
    }

    static Response exchange(URI address, String method, byte[] body, String token, String context) {
        HttpRequest.Builder request = HttpRequest.newBuilder(address)
                .header("Content-Type", "application/json")
                .method(
                        method,
                        body.length == 0
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofByteArray(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (context != null) {
            request.header(DelegatedContext.HEADER, context);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(
                    response.statusCode(),
                    TenancyStack.JSON.readTree(response.body().isEmpty() ? "{}" : response.body()));
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The context of exactly this request for the audience, with the binding of its declared route. */
    static String context(Actor actor, String audience, String method, URI address, byte[] body) {
        String path = address.getRawPath();
        DelegatedRoute route = HumanRoutes.all().stream()
                .filter(candidate -> Persons.matches(
                        new DelegatedRoute(
                                candidate.method(),
                                candidate.path().replaceAll("\\{[A-Za-z]+}", "{x}"),
                                candidate.operation(),
                                candidate.operationKey()),
                        method,
                        path))
                .findFirst()
                .orElse(null);
        RequestBinding binding = null;
        if (route != null && route.operation() != null) {
            binding = RequestBinding.of(
                    route.operation(),
                    route.operationKey().apply(body, address.getRawQuery()),
                    method,
                    path,
                    address.getRawQuery(),
                    body);
        }
        long now = Instant.now().getEpochSecond();
        return Persons.sign(new ContextSigner.Claims(
                audience,
                "api-gateway",
                actor.kind(),
                actor.name(),
                UUID.randomUUID(),
                binding == null ? "READ" : "MUTATE",
                actor.permissions(),
                actor.book() == null ? ScopeKind.TENANT : ScopeKind.BOOK,
                actor.tenant(),
                actor.book(),
                actor.account(),
                "L2",
                now,
                UUID.randomUUID(),
                1,
                1,
                now,
                now + 5,
                UUID.randomUUID(),
                binding == null ? null : binding.operation(),
                binding == null ? null : binding.operationKey(),
                binding == null ? null : binding.requestHash()));
    }

    /** A player who has joined: the actor carries the account as S02 would state it. */
    Actor join(Group group, UUID book, UUID subject) {
        Actor actor = player(group.tenant(), book, subject);
        Response joined = ok(post(actor, "/me", body("acceptTerms", true, "termsVersion", TERMS)));
        return actor.with(joined.id("accountId"));
    }

    Actor join(Group group) {
        return join(group, group.a(), UUID.randomUUID());
    }

    static Response ok(Response response) {
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(200);
        return response;
    }

    /** What S03 answers of an account that no restriction covers: after any restore nothing is known to be complete. */
    static String unrestricted() {
        return count("SELECT epoch FROM security_epoch") > 1 ? "UNKNOWN" : "PERMITTED";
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

    /** The second person approves what the first asked for. */
    Response decide(Actor approver, Response requested, String route, boolean approve) {
        return post(
                approver,
                "/" + route + "-changes/" + requested.text("changeId") + "/decision",
                body("digest", requested.text("digest"), "approve", approve));
    }

    static String jdbcUrl() {
        return "jdbc:postgresql://" + DB_HOST + ":5432/db_player_account";
    }

    static Connection connect(String role) throws SQLException {
        return DriverManager.getConnection(
                jdbcUrl(), "player_account_" + role, "player_account-" + role + "-synthetic");
    }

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

    static void as(String role, String... statements) throws SQLException {
        try (Connection connection = connect(role);
                Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    static void asOwner(String... statements) {
        try {
            as("owner", statements);
        } catch (SQLException e) {
            throw new IllegalStateException(String.join("; ", statements), e);
        }
    }

    /** The statements that the service prepared while the action ran. */
    static List<String> statements(Runnable action) {
        Stubs.SQL.clear();
        Stubs.recording = true;
        try {
            action.run();
        } finally {
            Stubs.recording = false;
        }
        return new CopyOnWriteArrayList<>(Stubs.SQL);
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
                WHERE NOT l.granted AND a.datname = current_database() AND a.usename = 'player_account_app'""";
        long deadline = System.nanoTime() + 2_500_000_000L;
        while (count(waiting) < sessions) {
            assertThat(System.nanoTime()).as("sessions waiting for a lock").isLessThan(deadline);
            Thread.onSpinWait();
        }
    }
}
