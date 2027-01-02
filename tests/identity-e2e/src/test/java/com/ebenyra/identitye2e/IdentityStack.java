package com.ebenyra.identitye2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identity.IdentityApplication;
import com.ebenyra.identity.adapter.out.crypto.Ed25519AuthorityKeys;
import com.ebenyra.identity.adapter.out.crypto.Es256ContextSigner;
import com.ebenyra.identity.application.port.AuthorityKeys;
import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.tenancypolicy.domain.Canonical;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * S02 against the real PostgreSQL of the test cluster, driven over HTTP with the runtime role. The directory of S01 is a
 * stand-in that encodes with the producer's own canonical form; the mailbox is synthetic and exists in tests only.
 */
final class IdentityStack {

    // Synthetic, local-only credentials.
    static final String EDGE = "synthetic-edge-token";
    static final String OTHER = "synthetic-other-workload-token";
    static final String DIRECTORY_TOKEN = "synthetic-identity-directory-token";
    static final String MAIL_TOKEN = "synthetic-mail-token";
    static final String API = "/internal/v1/identity";
    static final String SERVICE = "identity";
    static final String PASSWORD = "a long synthetic pass phrase 1";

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

    /** A brand host with its book, as the directory states it. */
    record Brand(UUID tenant, UUID book, UUID realm, UUID brandId, UUID domainId, String host) {}

    record Mail(String recipient, String kind, String host, String token) {}

    /** Time that a test moves forward. */
    static final class MovableClock extends Clock {

        private volatile Duration offset = Duration.ZERO;

        void advance(Duration duration) {
            offset = offset.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset);
        }
    }

    static final MovableClock CLOCK = new MovableClock();
    static final KeyPair AUTHORITY_ONE = keyPair();
    static final KeyPair AUTHORITY_TWO = keyPair();
    static final String BOOTSTRAP = "synthetic-bootstrap-token";
    static final String READER = "synthetic-facts-token";
    static final String RP_ID = "staff.synthetic.test";
    static final String ORIGIN = "https://" + RP_ID;
    static volatile boolean mailHangs;
    static volatile Runnable beforeSigning = () -> {};

    static final String GATEWAY = "synthetic-gateway-token";
    static final String TRADING = "synthetic-trading-token";
    static final String WITNESS = "synthetic-witness-token";

    /** Keys that exist for one test run. */
    static final JWKSet SIGNING_KEYS = new JWKSet(List.of(signingKey("k1"), signingKey("k2")));

    private static JWK signingKey(String id) {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(id).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair keyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String publicKey(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    @Configuration(proxyBeanMethods = false)
    static class TestClock {
        @Bean
        @Primary
        Clock movableClock() {
            return CLOCK;
        }

        /** The real signer, with a place where a test can pause between the reads and the signature. */
        @Bean
        @Primary
        ContextSigner pausingSigner() {
            ContextSigner real = new Es256ContextSigner(SIGNING_KEYS, "k1");
            return new ContextSigner() {
                @Override
                public boolean available() {
                    return real.available();
                }

                @Override
                public String sign(ContextSigner.Claims claims) {
                    beforeSigning.run();
                    return real.sign(claims);
                }

                @Override
                public List<Map<String, Object>> publicKeys() {
                    return real.publicKeys();
                }
            };
        }

        /** Keys that exist for one test run; the released image has its own. */
        @Bean
        @Primary
        AuthorityKeys testAuthorityKeys() {
            Properties keys = new Properties();
            keys.setProperty("key.one", publicKey(AUTHORITY_ONE));
            keys.setProperty("key.two", publicKey(AUTHORITY_TWO));
            return new Ed25519AuthorityKeys(keys, false);
        }
    }

    /** The chained directory of S01, held in memory. */
    static final class StubDirectory {

        /** A copy that reaches beyond any backup of these tests. */
        static final String COPY_COMPLETE = "{\"facts\":[],\"next\":null,\"keys\":[],\"marks\":[],\"witness\":"
                + "{\"epoch\":1000000,\"number\":1,\"factsEpoch\":1000000,\"factsPosition\":1000000000,"
                + "\"copiedAt\":\"2027-01-01T00:00:00Z\",\"alarm\":false}}";

        private record Change(long position, String type, UUID id, Map<String, String> record, String digest) {}

        private final List<Change> changes = new ArrayList<>();
        private final HttpServer server;
        private long epoch = 1;
        volatile boolean down;

        /** What S01 holds of the security of staff, for the import after a restore. */
        volatile String subjectSecurity = COPY_COMPLETE;

        /** What S03 holds of the security of players, and whether it answers. */
        volatile String playerSecurity = COPY_COMPLETE;

        volatile boolean playersDown;

        /** What S03 answers for the account of a subject: nothing, unless a test says otherwise. */
        volatile String account = "{}";

        StubDirectory() {
            server = serve(this::answer);
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        synchronized void put(String type, UUID id, Map<String, String> record) {
            long position = changes.size() + 1L;
            String previous = changes.isEmpty()
                    ? Canonical.origin(epoch)
                    : changes.getLast().digest();
            String digest = Canonical.chain(previous, epoch, position, type, id.toString(), record);
            changes.add(new Change(position, type, id, Map.copyOf(record), digest));
        }

        private synchronized String page(Map<String, String> query) {
            long after = Long.parseLong(query.get("after"));
            long watermark = query.containsKey("until") ? Long.parseLong(query.get("until")) : changes.size();
            List<Change> page = changes.stream()
                    .filter(change -> change.position() > after && change.position() <= watermark)
                    .limit(100)
                    .toList();
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("epoch", epoch);
            answer.put(
                    "changes",
                    page.stream()
                            .map(change -> Map.of(
                                    "position", change.position(),
                                    "recordType", change.type(),
                                    "recordId", change.id(),
                                    "record", change.record(),
                                    "digest", change.digest()))
                            .toList());
            answer.put("nextAfter", page.isEmpty() ? after : page.getLast().position());
            answer.put("watermark", watermark);
            answer.put("afterDigest", digestAt(after));
            answer.put("watermarkDigest", digestAt(watermark));
            return JSON.writeValueAsString(answer);
        }

        private String digestAt(long position) {
            return position == 0
                    ? Canonical.origin(epoch)
                    : changes.get((int) position - 1).digest();
        }

        private void answer(HttpExchange exchange) throws IOException {
            if (down
                    || !("Bearer " + DIRECTORY_TOKEN)
                            .equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 503, "{}");
                return;
            }
            if (exchange.getRequestURI().getPath().startsWith("/internal/v1/player-accounts/")) {
                boolean security = exchange.getRequestURI().getPath().endsWith("/subject-security");
                reply(exchange, playersDown ? 503 : 200, security ? playerSecurity : account);
                return;
            }
            if (exchange.getRequestURI().getPath().endsWith("/subject-security")) {
                reply(exchange, 200, subjectSecurity);
                return;
            }
            Map<String, String> query = new HashMap<>();
            for (String pair : exchange.getRequestURI().getQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                query.put(parts[0], parts[1]);
            }
            reply(exchange, 200, page(query));
        }
    }

    static final UUID GOOGLE_TENANT = UUID.fromString("00000000-0000-4000-8000-00000000009a");
    static final UUID GOOGLE_REALM = UUID.fromString("00000000-0000-4000-8000-00000000009b");
    static final String SECURITY = "synthetic-containment-token";
    static final StubProvider PROVIDER = new StubProvider();
    static volatile boolean mailDown;

    static final StubDirectory DIRECTORY = new StubDirectory();
    static final List<Mail> MAILBOX = new CopyOnWriteArrayList<>();
    private static final HttpServer MAIL = serve(exchange -> {
        JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
        if (mailHangs) {
            pause(10_000);
        }
        if (mailDown || mailHangs) {
            reply(exchange, 503, "{}");
            return;
        }
        MAILBOX.add(new Mail(
                body.path("recipient").asString(""),
                body.path("kind").asString(""),
                body.path("host").asString(""),
                body.path("token").asString("")));
        reply(exchange, 202, "{}");
    });

    private static IdentityStack instance;
    private static int sources;

    final ConfigurableApplicationContext service;

    private IdentityStack() {
        service = start(1);
    }

    static synchronized IdentityStack shared() {
        if (instance == null) {
            instance = new IdentityStack();
        }
        return instance;
    }

    static ConfigurableApplicationContext start(long floor, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + jdbcUrl(),
                "--EBENYRA_DB_APP_PASSWORD=identity-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=identity-owner-synthetic",
                "--EBENYRA_SECURITY_EPOCH_FLOOR=" + floor,
                "--EBENYRA_TENANCY_URL=" + DIRECTORY.url(),
                "--EBENYRA_TENANCY_TOKEN=" + DIRECTORY_TOKEN,
                "--EBENYRA_PLAYER_ACCOUNT_URL=" + DIRECTORY.url(),
                "--EBENYRA_PLAYER_ACCOUNT_TOKEN=" + DIRECTORY_TOKEN,
                "--EBENYRA_MAIL_URL=http://127.0.0.1:" + MAIL.getAddress().getPort(),
                "--EBENYRA_MAIL_TOKEN=" + MAIL_TOKEN,
                "--ebenyra.identity.directory-delay=200ms",
                "--ebenyra.identity.monitor-delay=500ms",
                "--ebenyra.identity.notice-delay=100ms",
                "--ebenyra.identity.import-delay=200ms",
                "--ebenyra.identity.minimum-response=400ms",
                "--EBENYRA_ATTEMPT_PEPPER=synthetic-test-pepper-0123456789abcdef",
                "--EBENYRA_DECISION_KEY_1=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--EBENYRA_FACTOR_KEY_1=" + Base64.getEncoder().encodeToString(new byte[32]),
                "--EBENYRA_GOOGLE_ISSUER=" + PROVIDER.issuer(),
                "--ebenyra.identity.google.clients[" + GOOGLE_TENANT + "].id=" + StubProvider.CLIENT,
                "--ebenyra.identity.google.clients[" + GOOGLE_TENANT + "].secret=" + StubProvider.SECRET,
                "--ebenyra.auth.callers.security.token-sha256=" + TenancyStack.sha(SECURITY),
                "--ebenyra.auth.callers.security.permissions=identity:containment",
                "--ebenyra.auth.callers.edge.token-sha256=" + TenancyStack.sha(EDGE),
                "--ebenyra.auth.callers.edge.permissions=identity:edge",
                "--ebenyra.identity.webauthn.rp-id=" + RP_ID,
                "--ebenyra.identity.webauthn.origins=" + ORIGIN,
                "--ebenyra.identity.environment=test",
                "--ebenyra.identity.deployment=e2e",
                "--ebenyra.auth.callers.release.token-sha256=" + TenancyStack.sha(BOOTSTRAP),
                "--ebenyra.auth.callers.release.permissions=identity:bootstrap",
                "--ebenyra.auth.callers.reader.token-sha256=" + TenancyStack.sha(READER),
                "--ebenyra.auth.callers.reader.permissions=identity:facts",
                "--ebenyra.auth.callers.other.token-sha256=" + TenancyStack.sha(OTHER),
                "--ebenyra.auth.callers.other.permissions=tenancy:directory.read",
                "--ebenyra.auth.callers.api-gateway.token-sha256=" + TenancyStack.sha(GATEWAY),
                "--ebenyra.auth.callers.api-gateway.permissions=identity:evaluate",
                "--ebenyra.auth.callers.trading-operations.token-sha256=" + TenancyStack.sha(TRADING),
                "--ebenyra.auth.callers.trading-operations.permissions="
                        + "identity:standing-authority,identity:session-checks",
                "--ebenyra.identity.presenters[api-gateway].targets[trading-operations]="
                        + "trading:read,trading:instruct,trading:publish,trading:protect,events:write,catalog:write,"
                        + "prices:read,models:write,models:approve,board:withdraw",
                "--ebenyra.identity.presenters[api-gateway].targets[experience-query]="
                        + "experience:read,identity:self,account:self.read,trading:read",
                "--ebenyra.identity.askers[trading-operations]="
                        + "trading:read,trading:instruct,trading:publish,events:write",
                "--ebenyra.identity.signing.read-sample=1",
                "--ebenyra.auth.callers.tenancy-policy.token-sha256=" + TenancyStack.sha(WITNESS),
                "--ebenyra.auth.callers.tenancy-policy.permissions=identity:security-chain.read,"
                        + "identity:staff-security.read,identity:tenant-recovery.read,identity:operator-change"));
        // A repeated argument would be joined into a list, so an extra one replaces the usual one.
        for (String argument : extra) {
            String name = argument.substring(0, argument.indexOf('=') + 1);
            args.removeIf(usual -> usual.startsWith(name));
            args.add(argument);
        }
        return IdentityApplication.builder().sources(TestClock.class).run(args.toArray(String[]::new));
    }

    /** A new tenant, book and brand with a verified host, and the policy that allows local registration. */
    static Brand brand(Map<String, String> policy) {
        UUID tenant = UUID.randomUUID();
        return brand(tenant, UUID.randomUUID(), policy);
    }

    static Brand brand() {
        return brand(Map.of());
    }

    static Brand brand(UUID tenant, UUID realm, Map<String, String> policy) {
        Brand brand = new Brand(
                tenant,
                UUID.randomUUID(),
                realm,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "b" + UUID.randomUUID().toString().substring(0, 8) + ".synthetic.test");
        publishBook(brand, policy);
        DIRECTORY.put(
                "BRAND",
                brand.brandId(),
                Map.of("tenantId", tenant.toString(), "bookId", brand.book().toString(), "state", "ACTIVE"));
        publishDomain(brand, "VERIFIED");
        awaitDirectory();
        return brand;
    }

    static void publishDomain(Brand brand, String state) {
        DIRECTORY.put(
                "DOMAIN",
                brand.domainId(),
                Map.of(
                        "tenantId", brand.tenant().toString(),
                        "host", brand.host(),
                        "brandId", brand.brandId().toString(),
                        "state", state));
    }

    static void publishBook(Brand brand, Map<String, String> overrides) {
        Map<String, String> record = new LinkedHashMap<>();
        record.put("tenantId", brand.tenant().toString());
        record.put("realmId", brand.realm().toString());
        record.put("usableState", "ACTIVE");
        record.put("confirmed", "true");
        record.put("policy.value.auth.sign-in-methods", "local");
        record.put("policy.value.auth.player-mfa-required", "false");
        record.put("policy.value.auth.minimum-assurance", "AAL1");
        record.put("policy.value.session.max-idle-minutes", "60");
        record.put("policy.value.session.max-absolute-minutes", "1440");
        record.put("policy.value.access.player-registration", "true");
        record.putAll(overrides);
        record.values().removeIf(String::isEmpty);
        DIRECTORY.put("BOOK", brand.book(), record);
    }

    /** Long enough for the background refresh to have read what was published. */
    static void awaitDirectory() {
        pause(700);
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    /** As the edge does, states a source for every request that does not name one. */
    Response post(String path, Object body) {
        if (body instanceof Map<?, ?> given && !given.containsKey("source")) {
            Map<Object, Object> stated = new LinkedHashMap<>(given);
            stated.put("source", source());
            return call(service, EDGE, "POST", path, stated);
        }
        return call(service, EDGE, "POST", path, body);
    }

    static Response call(
            ConfigurableApplicationContext context, String token, String method, String path, Object body) {
        String port = context.getEnvironment().getProperty("local.server.port");
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + API + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(
                method,
                body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(
                    response.statusCode(), JSON.readTree(response.body().isEmpty() ? "{}" : response.body()));
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A source address of its own, so that the limits of one test do not reach another. */
    static synchronized String source() {
        sources++;
        return "10." + (sources / 250) + "." + (sources % 250) + ".7";
    }

    static String email() {
        return "p" + UUID.randomUUID().toString().substring(0, 12) + "@synthetic.test";
    }

    static Map<String, Object> body(Object... pairs) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                body.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return body;
    }

    /** The next message of this kind to the address, waiting for the queue of the mailer. */
    static Mail mail(String recipient, String kind, int index) {
        for (int i = 0; i < 100; i++) {
            List<Mail> found = MAILBOX.stream()
                    .filter(mail ->
                            mail.recipient().equals(recipient) && mail.kind().equals(kind))
                    .toList();
            if (found.size() > index) {
                return found.get(index);
            }
            pause(50);
        }
        throw new AssertionError("No " + kind + " message");
    }

    Response register(Brand brand, String email) {
        return post("/registrations", body("host", brand.host(), "email", email, "source", source()));
    }

    Response verify(Brand brand, String token, String password) {
        return post(
                "/verifications",
                body("host", brand.host(), "token", token, "password", password, "acceptTerms", true));
    }

    /** A verified player with {@link #PASSWORD}. */
    String player(Brand brand) {
        String email = email();
        assertThat(register(brand, email).status()).isEqualTo(202);
        assertThat(verify(brand, mail(email, "VERIFY", 0).token(), PASSWORD).status())
                .isEqualTo(200);
        return email;
    }

    Response signIn(Brand brand, String email, String password, String source, String device, String previous) {
        return post(
                "/sessions",
                body(
                        "host", brand == null ? null : brand.host(),
                        "email", email,
                        "password", password,
                        "source", source,
                        "deviceToken", device,
                        "previousHandle", previous));
    }

    Response signIn(Brand brand, String email, String password) {
        return signIn(brand, email, password, source(), null, null);
    }

    String session(Brand brand, String email) {
        Response response = signIn(brand, email, PASSWORD);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.text("handle");
    }

    Response current(Brand brand, String handle, boolean activity) {
        return post(
                "/sessions/current",
                body("handle", handle, "host", brand == null ? null : brand.host(), "activity", activity));
    }

    /** The tenant that a pending change is of, null for the platform. */
    UUID tenantOfChange(String changeId) {
        try (Connection connection = connect("owner");
                var query = connection.prepareStatement("SELECT tenant_id FROM access_change WHERE id = ?")) {
            query.setObject(1, UUID.fromString(changeId));
            try (var row = query.executeQuery()) {
                return row.next() ? row.getObject(1, UUID.class) : null;
            }
        } catch (SQLException failed) {
            throw new IllegalStateException(failed);
        }
    }

    static String jdbcUrl() {
        return "jdbc:postgresql://" + DB_HOST + ":5432/db_" + SERVICE;
    }

    static Connection connect(String role) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), SERVICE + "_" + role, SERVICE + "-" + role + "-synthetic");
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
            throw new IllegalStateException(e);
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
            throw new IllegalStateException(e);
        }
    }

    static String subjectOf(String email) {
        return value("SELECT subject_id FROM login_name WHERE email = ? AND verified_at IS NOT NULL", email);
    }

    interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    static HttpServer serve(Handler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", handler::handle);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
