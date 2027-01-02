package com.ebenyra.apigateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The routes of people in front of a stub that plays S02 and an owner (A-AUT-16, A-PLY-07, A-OPS-07). */
class EdgeGatewayTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOOK = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final String STAFF = "staff.synthetic.test";
    private static final String BRAND = "a.synthetic.test";

    /** What is asked of S02 for a visitor of the brand whose book is closed to the public. */
    private static final String CLOSED_QUESTION = "closed.synthetic.test";

    private record Received(String path, String query, Map<String, List<String>> headers, String body) {}

    private static final List<Received> RECEIVED = new CopyOnWriteArrayList<>();
    private static volatile boolean identityDown;
    private static volatile long identityDelay;
    private static HttpServer stub;
    private static ConfigurableApplicationContext gateway;
    private static int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.setExecutor(Executors.newCachedThreadPool());
        stub.createContext("/", EdgeGatewayTest::answer);
        stub.start();
        String address = "http://127.0.0.1:" + stub.getAddress().getPort();
        String unused = "0".repeat(63);
        gateway = ApiGatewayApplication.builder()
                .run(
                        "--server.port=0",
                        "--management.server.port=0",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--EBENYRA_CALLER_PLAYER_SHA256=" + unused + "1",
                        "--EBENYRA_CALLER_PLAYER_SCOPES=" + TENANT + "/" + BOOK,
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + unused + "2",
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + TENANT + "/" + BOOK,
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + unused + "3",
                        "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=" + TENANT + "/" + BOOK,
                        "--EBENYRA_EXPERIENCE_URL=" + address,
                        "--EBENYRA_TRADING_URL=" + address,
                        "--EBENYRA_PUBLICATION_URL=" + address,
                        "--EBENYRA_FEED_URL=" + address,
                        "--EBENYRA_STAFF_HOST=" + STAFF,
                        "--EBENYRA_IDENTITY_URL=" + address,
                        "--EBENYRA_IDENTITY_TOKEN=synthetic-gateway-at-identity",
                        "--EBENYRA_IDENTITY_DEADLINE=1s",
                        "--EBENYRA_TENANCY_URL=" + address,
                        "--EBENYRA_TENANCY_TOKEN=synthetic-gateway-at-tenancy",
                        "--EBENYRA_PLAYERS_URL=" + address,
                        "--EBENYRA_PLAYERS_TOKEN=synthetic-gateway-at-players",
                        "--EBENYRA_PUBLICATION_TOKEN=synthetic-gateway-at-board",
                        "--EBENYRA_EXPERIENCE_TOKEN=synthetic-gateway-at-reads",
                        "--EBENYRA_DELEGATED_GROUPS=board,experience,ticker");
        port = Integer.parseInt(gateway.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    static void stop() {
        gateway.close();
        stub.stop(0);
    }

    @BeforeEach
    void reset() {
        RECEIVED.clear();
        identityDown = false;
        identityDelay = 0;
    }

    private static void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        RECEIVED.add(new Received(path, exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders(), body));
        boolean identity = path.startsWith("/internal/v1/identity");
        int status = 200;
        String answer = "{\"status\":\"OK\"}";
        if (identity && identityDown) {
            status = 500;
        } else if (path.endsWith("/hosts")) {
            answer = "{\"tenantId\":\"" + TENANT + "\",\"bookId\":\""
                    + (body.contains("closed.synthetic.test") ? OTHER : BOOK) + "\"}";
        } else if (path.endsWith("/evaluations")) {
            try {
                Thread.sleep(identityDelay);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (body.contains("\"handle\":\"unknown\"") || body.contains(CLOSED_QUESTION)) {
                status = 403;
                answer = "{\"code\":\"SESSION_INVALID\"}";
            } else if (body.contains("\"handle\":\"restricted\"")) {
                status = 403;
                answer = "{\"code\":\"ENROLMENT_REQUIRED\"}";
            } else if (body.contains("\"handle\":\"unresolved\"")) {
                status = 503;
                answer = "{\"code\":\"POLICY_UNRESOLVED\",\"retryable\":true}";
            } else {
                String claims = Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString("{\"sub\":\"person-1\"}".getBytes(StandardCharsets.UTF_8));
                answer = "{\"context\":\"e30." + claims + ".c2ln\"}";
            }
        } else if (identity && body.contains("\"handle\":\"stale\"")) {
            status = 403;
            answer = "{\"code\":\"SESSION_INVALID\"}";
        } else if (path.endsWith("/identity/sessions")) {
            answer = "{\"status\":\"SIGNED_IN\",\"handle\":\"new-handle\",\"deviceToken\":\"new-device\"}";
        } else if (path.endsWith("/federated/complete")) {
            answer = "{\"status\":\"SIGNED_IN\",\"handle\":\"federated-handle\"}";
        }
        byte[] sent = answer.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, sent.length);
        exchange.getResponseBody().write(sent);
        exchange.close();
    }

    private HttpResponse<String> send(String method, String host, String path, String body, String... headers) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Host", host)
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String[] change(String host, String... more) {
        var headers = new java.util.ArrayList<>(List.of("Origin", "http://" + host, "Ebenyra-Request", "1"));
        headers.addAll(List.of(more));
        return headers.toArray(String[]::new);
    }

    private static String player(String handle) {
        return "__Host-ebenyra-player=" + handle;
    }

    private static String staff(String handle) {
        return "__Host-ebenyra-staff=" + handle;
    }

    private static long evaluations() {
        return RECEIVED.stream().filter(r -> r.path().endsWith("/evaluations")).count();
    }

    /** A-AUT-16: sign-in needs origin and header, and what only a cookie may hold never reaches the script. */
    @Test
    void signInSetsHardenedCookiesAndRefusesForeignOrigins() {
        String path = "/player/v1/auth/sessions";
        String body = "{\"email\":\"p@synthetic.test\",\"password\":\"x\"}";

        assertThat(send("POST", BRAND, path, body).statusCode()).isEqualTo(403);
        assertThat(send("POST", BRAND, path, body, "Origin", "http://evil.test", "Ebenyra-Request", "1")
                        .statusCode())
                .isEqualTo(403);
        assertThat(send("POST", BRAND, path, body, "Origin", "http://" + BRAND).statusCode())
                .isEqualTo(403);
        assertThat(RECEIVED).isEmpty();

        var signedIn = send("POST", BRAND, path, body, change(BRAND, "Cookie", player("old-handle")));

        assertThat(signedIn.statusCode()).isEqualTo(200);
        assertThat(signedIn.body()).doesNotContain("new-handle", "new-device");
        assertThat(signedIn.headers().allValues("Set-Cookie"))
                .containsExactly(
                        "__Host-ebenyra-player=new-handle; Path=/; Secure; HttpOnly; SameSite=Strict",
                        "__Host-ebenyra-player-device=new-device; Path=/; Secure; HttpOnly; SameSite=Strict; "
                                + "Max-Age=7776000");
        assertThat(RECEIVED)
                .singleElement()
                .satisfies(received -> assertThat(received.body())
                        .contains("\"host\":\"" + BRAND + "\"", "\"previousHandle\":\"old-handle\"", "\"source\":"));
        assertThat(send("POST", BRAND, path, "{\"host\":\"b.synthetic.test\"}", change(BRAND))
                        .statusCode())
                .isEqualTo(400);
    }

    /** A-AUT-16: the cookie of the other audience is not read, and hosts keep the audiences apart. */
    @Test
    void anotherAudiencesCookieOrHostGivesNothing() {
        assertThat(send("GET", STAFF, "/staff/v1/players", null, "Cookie", player("h"), "Ebenyra-Scope", "platform")
                        .statusCode())
                .isEqualTo(401);
        assertThat(send("GET", BRAND, "/staff/v1/players", null, "Cookie", staff("h"))
                        .statusCode())
                .isEqualTo(404);
        assertThat(send("GET", STAFF, "/player/v1/me/account", null, "Cookie", player("h"))
                        .statusCode())
                .isEqualTo(404);
        assertThat(RECEIVED).isEmpty();
    }

    /** No header of the browser reaches S02 or an owner; the gateway's credential and the context do. */
    @Test
    void aDelegatedReadCarriesOnlyTheGatewaysCredentialAndTheContext() {
        var response = send(
                "GET",
                BRAND,
                "/player/v1/me/account",
                null,
                "Cookie",
                player("h-read"),
                "Authorization",
                "Bearer stolen",
                "X-Forwarded-For",
                "10.0.0.1",
                "Ebenyra-Delegated-Context",
                "forged");

        assertThat(response.statusCode()).isEqualTo(200);
        Received owner = RECEIVED.getLast();
        assertThat(owner.path()).isEqualTo("/internal/v1/player-accounts/me");
        assertThat(owner.headers().get("Authorization")).containsExactly("Bearer synthetic-gateway-at-players");
        assertThat(owner.headers().get("Ebenyra-delegated-context"))
                .singleElement()
                .isNotEqualTo("forged");
        assertThat(owner.headers().keySet()).doesNotContain("Cookie", "X-forwarded-for", "Ebenyra-scope", "Origin");
        assertThat(RECEIVED.get(1).body()).doesNotContain("10.0.0.1", "stolen");
    }

    /** A-PLY-07, gateway part: the host names the book, and a scope of another book is not seen from it. */
    @Test
    void aBrandHostReachesItsOwnBookOnly() {
        String own = "tenant/" + TENANT + "/book/" + BOOK;

        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("h"), "Ebenyra-Scope", own)
                        .statusCode())
                .isEqualTo(200);
        assertThat(send(
                                "GET",
                                BRAND,
                                "/player/v1/me/account",
                                null,
                                "Cookie",
                                player("h"),
                                "Ebenyra-Scope",
                                "tenant/" + TENANT + "/book/" + OTHER)
                        .statusCode())
                .isEqualTo(404);
        assertThat(send("GET", BRAND, "/player/v1/me/account?bookId=" + OTHER, null, "Cookie", player("h"))
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void staffNameTheirScopeAndAChangeIsBoundAndNeverCached() {
        String path = "/staff/v1/organization/books/" + BOOK + "/suspension";
        String scope = "tenant/" + TENANT + "/book/" + BOOK;
        String body = "{\"idempotencyKey\":\"k-1\",\"reason\":\"r\",\"tenantId\":\"" + TENANT + "\"}";

        assertThat(send("POST", STAFF, path, body, change(STAFF, "Cookie", staff("s")))
                        .statusCode())
                .isEqualTo(400);
        for (int i = 0; i < 2; i++) {
            assertThat(send("POST", STAFF, path, body, change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", scope))
                            .statusCode())
                    .isEqualTo(200);
        }

        assertThat(evaluations()).isEqualTo(2);
        assertThat(RECEIVED.getFirst().body())
                .contains(
                        "\"accessClass\":\"MUTATE\"",
                        "\"operation\":\"s01.book.suspend\"",
                        "\"operationKey\":\"k-1\"",
                        "\"requestHash\":\"");
        assertThat(RECEIVED.getLast().body()).isEqualTo(body);
        assertThat(send(
                                "POST",
                                STAFF,
                                path,
                                "{\"idempotencyKey\":\"k\",\"reason\":\"" + "x".repeat(65_536) + "\"}",
                                change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", scope))
                        .body())
                .contains("REQUEST_TOO_LARGE");
    }

    /** The approval of a protective closure asks for the protective permission as well. */
    @Test
    void theContextOfAClosureDecisionAsksForTheProtectivePermission() {
        send(
                "POST",
                STAFF,
                "/staff/v1/players/closure-changes/" + OTHER + "/decision",
                "{\"idempotencyKey\":\"k-2\",\"digest\":\"d\",\"approve\":true,\"reason\":\"r\"}",
                change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", "tenant/" + TENANT + "/book/" + BOOK));

        assertThat(RECEIVED.getFirst().body())
                .contains("\"required\":[\"players:close\"]", "\"optional\":[\"players:restrict.protective\"]");
    }

    /** A-OPS-07: reads live on their context for 5 s at most, sign-out ends it at once and clears the browser. */
    @Test
    void anOutageOfTheAuthorityIsDeniedAndSignOutStillClearsTheBrowser() throws InterruptedException {
        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("out"))
                        .statusCode())
                .isEqualTo(200);
        identityDown = true;
        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("out"))
                        .statusCode())
                .isEqualTo(200);
        assertThat(evaluations()).isEqualTo(1);

        var signOut =
                send("POST", BRAND, "/player/v1/me/sessions/sign-out", "{}", change(BRAND, "Cookie", player("out")));
        assertThat(signOut.statusCode()).isEqualTo(503);
        assertThat(signOut.body()).contains("AUTHORITY_UNAVAILABLE");
        // The browser is signed out, and the handle stays only where it opens nothing but another sign-out.
        assertThat(signOut.headers().allValues("Set-Cookie"))
                .containsExactly(
                        "__Host-ebenyra-player=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0",
                        "__Host-ebenyra-player-ending=out; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=43200");

        var after = send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("out"));
        assertThat(after.statusCode()).isEqualTo(503);
        assertThat(after.body()).contains("AUTHORITY_UNAVAILABLE");

        identityDown = false;
        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("late"))
                        .statusCode())
                .isEqualTo(200);
        identityDown = true;
        Thread.sleep(5200);
        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("late"))
                        .statusCode())
                .isEqualTo(503);

        identityDown = false;
        identityDelay = 2000;
        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("slow"))
                        .statusCode())
                .isEqualTo(503);
    }

    @Test
    void anUnknownHandleIsRememberedForOneSecondAndItsCookieRemoved() {
        for (int i = 0; i < 2; i++) {
            var refused = send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("unknown"));
            assertThat(refused.statusCode()).isEqualTo(401);
            assertThat(refused.body()).contains("UNAUTHENTICATED");
            assertThat(refused.headers().allValues("Set-Cookie"))
                    .singleElement()
                    .asString()
                    .contains("Max-Age=0");
        }
        assertThat(evaluations()).isEqualTo(1);
    }

    /** The one exception: a navigation from the provider, protected by the pre-login cookie; its query stays here. */
    @Test
    void theCallbackOfAProviderNeedsThePreLoginCookieAndAnswersWithAPageOfItsOwn() {
        String path = "/player/v1/auth/federated/callback?state=abc&code=4%2F0A&scope=openid+email%20x";

        assertThat(send("GET", BRAND, path, null).statusCode()).isEqualTo(401);
        var back = send("GET", BRAND, path, null, "Cookie", "__Host-ebenyra-player-prelogin=browser-1");

        assertThat(back.statusCode()).isEqualTo(200);
        assertThat(back.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("text/html"));
        assertThat(back.body()).contains("url=/?signIn=SIGNED_IN").doesNotContain("federated-handle");
        assertThat(back.headers().allValues("Set-Cookie"))
                .anyMatch(cookie -> cookie.startsWith("__Host-ebenyra-player=federated-handle"));
        assertThat(RECEIVED).singleElement().satisfies(received -> {
            assertThat(received.query()).isNull();
            assertThat(received.body()).contains("\"code\":\"4/0A\"", "\"browserToken\":\"browser-1\"");
        });
    }

    @Test
    void whatHasNoRouteIsLeftToTheWorkloadFilterAndReachesNothing() {
        assertThat(send("GET", STAFF, "/staff/v1/organization/unknown", null, "Cookie", staff("s"))
                        .statusCode())
                .isEqualTo(401);
        assertThat(RECEIVED).isEmpty();
    }

    /** A sign-out without an answer can be asked again, and ends when S02 has answered. */
    @Test
    void anUnansweredSignOutIsAskedAgainWithTheRetainedHandleOnly() {
        String path = "/player/v1/me/sessions/sign-out";
        String ending = "__Host-ebenyra-player-ending=kept";

        assertThat(send("GET", BRAND, "/player/v1/me/account", null, "Cookie", ending)
                        .statusCode())
                .isEqualTo(401);
        assertThat(send("POST", BRAND, path, "{}", change(BRAND)).statusCode()).isEqualTo(401);
        assertThat(RECEIVED).isEmpty();

        var again = send("POST", BRAND, path, "{}", change(BRAND, "Cookie", ending));

        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(RECEIVED.getLast().body()).contains("\"handle\":\"kept\"");
        assertThat(again.headers().allValues("Set-Cookie"))
                .containsExactly(
                        "__Host-ebenyra-player=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0",
                        "__Host-ebenyra-player-ending=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0");
    }

    /** A new sign-in does not lose the handle whose sign-out got no answer: both are ended, each on its own answer. */
    @Test
    void aSignOutAfterANewSignInEndsBothHandles() {
        String path = "/player/v1/me/sessions/sign-out";
        String both = player("newer") + "; __Host-ebenyra-player-ending=older";
        identityDown = true;

        var unanswered = send("POST", BRAND, path, "{}", change(BRAND, "Cookie", both));

        assertThat(unanswered.statusCode()).isEqualTo(503);
        assertThat(unanswered.headers().allValues("Set-Cookie"))
                .contains("__Host-ebenyra-player-ending=newer.older; Path=/; Secure; HttpOnly; SameSite=Strict; "
                        + "Max-Age=43200");

        identityDown = false;
        RECEIVED.clear();
        var answered =
                send("POST", BRAND, path, "{}", change(BRAND, "Cookie", "__Host-ebenyra-player-ending=newer.older"));

        assertThat(answered.statusCode()).isEqualTo(200);
        assertThat(RECEIVED)
                .extracting(Received::body)
                .satisfiesExactly(
                        first -> assertThat(first).contains("\"handle\":\"newer\""),
                        second -> assertThat(second).contains("\"handle\":\"older\""));
        assertThat(answered.headers().allValues("Set-Cookie"))
                .contains("__Host-ebenyra-player-ending=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0");
    }

    /** Only a handle that S02 calls no session costs the browser its cookie. */
    @Test
    void aSessionThatIsOnlyLimitedOrUnjudgedKeepsItsCookie() {
        var restricted = send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("restricted"));
        assertThat(restricted.statusCode()).isEqualTo(403);
        assertThat(restricted.body()).contains("ENROLMENT_REQUIRED");
        var unresolved = send("GET", BRAND, "/player/v1/me/account", null, "Cookie", player("unresolved"));
        assertThat(unresolved.statusCode()).isEqualTo(503);
        assertThat(unresolved.body()).contains("POLICY_UNRESOLVED", "\"retryable\":true");
        // A change forgets the session here first; the refusal of the replaced handle leaves the newer cookie alone.
        var replaced = send("POST", BRAND, "/player/v1/auth/password", "{}", change(BRAND, "Cookie", player("stale")));
        assertThat(replaced.statusCode()).isEqualTo(401);

        for (var answer : List.of(restricted, unresolved, replaced)) {
            assertThat(answer.headers().allValues("Set-Cookie")).isEmpty();
        }
    }

    /** The scope of a staff command on S02 is the tenant it acts on. */
    @Test
    void aStaffCommandOnIdentityNamesTheTenantOfItsScope() {
        String tenantScope = "tenant/" + TENANT;
        String own = "\"tenantId\":\"" + TENANT + "\"";
        String other = "\"tenantId\":\"" + OTHER + "\"";
        String roles = "/staff/v1/access/roles";
        String appointments = "/staff/v1/access/tenants/" + TENANT + "/appointments";

        for (String[] refused : new String[][] {
            {roles, "platform", "{" + own + "}"},
            {roles, tenantScope, "{}"},
            {roles, tenantScope, "{" + other + "}"},
            {appointments, "platform", "{}"},
            {appointments, "tenant/" + OTHER, "{}"},
            {appointments, tenantScope, "{" + other + "}"},
            {roles, "platform", "{\"bookId\":\"" + BOOK + "\"}"},
            {roles, tenantScope + "/book/" + BOOK, "{" + own + "}"}
        }) {
            assertThat(send(
                                    "POST",
                                    STAFF,
                                    refused[0],
                                    refused[2],
                                    change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", refused[1]))
                            .statusCode())
                    .as(String.join(" ", refused))
                    .isEqualTo(400);
        }
        assertThat(RECEIVED).isEmpty();
        for (String[] accepted : new String[][] {
            {roles, "platform", "{}"}, {roles, tenantScope, "{" + own + "}"}, {appointments, tenantScope, "{}"}
        }) {
            assertThat(send(
                                    "POST",
                                    STAFF,
                                    accepted[0],
                                    accepted[2],
                                    change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", accepted[1]))
                            .statusCode())
                    .as(String.join(" ", accepted))
                    .isEqualTo(200);
        }
    }

    /** Two brands, two visitors: what one book refuses says nothing about the other. */
    @Test
    void anonymousAnswersOfOneBrandAreNotThoseOfAnother() {
        String path = "/player/v1/events";

        assertThat(send("GET", CLOSED_QUESTION, path, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", BRAND, path, null).statusCode()).isEqualTo(200);
        assertThat(send("GET", CLOSED_QUESTION, path, null).statusCode()).isEqualTo(401);

        Received owner = RECEIVED.stream()
                .filter(received -> received.path().equals("/v1/events"))
                .findFirst()
                .orElseThrow();
        assertThat(owner.headers().get("Authorization")).containsExactly("Bearer synthetic-gateway-at-reads");
        assertThat(owner.headers().get("Ebenyra-delegated-context")).hasSize(1);
    }

    /** The board of a book for staff: protective and full permissions by route, bound to the request. */
    @Test
    void theRoutesOfTheBoardAskForTheirPermissionsAndReachTheirOwner() {
        String scope = "tenant/" + TENANT + "/book/" + BOOK;
        String body = "{\"tenantId\":\"" + TENANT + "\",\"bookId\":\"" + BOOK
                + "\",\"idempotencyKey\":\"k-9\",\"reason\":\"r\"}";

        var answer = send(
                "POST",
                STAFF,
                "/staff/v1/board/takedown",
                body,
                change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", scope));

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(RECEIVED.getFirst().body())
                .contains("\"required\":[\"board:withdraw\"]", "\"operation\":\"s14.board.takedown\"");
        assertThat(RECEIVED.getLast().path()).isEqualTo("/internal/v1/board/takedown");
        assertThat(RECEIVED.getLast().headers().get("Authorization"))
                .containsExactly("Bearer synthetic-gateway-at-board");
        RECEIVED.clear();
        send(
                "POST",
                STAFF,
                "/staff/v1/board/events/" + OTHER,
                body,
                change(STAFF, "Cookie", staff("s"), "Ebenyra-Scope", scope));
        assertThat(RECEIVED.getFirst().body())
                .contains("\"required\":[\"board:withdraw\"]", "\"optional\":[\"board:write\"]");
    }
}
