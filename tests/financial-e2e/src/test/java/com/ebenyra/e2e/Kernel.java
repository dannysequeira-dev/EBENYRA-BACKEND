package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.ledger.container.LedgerApplication;
import com.ebenyra.reconciliation.ReconciliationApplication;
import com.ebenyra.transactions.container.TransactionsApplication;
import com.ebenyra.wallet.container.WalletApplication;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The three services over real HTTP and three private PostgreSQL databases, with fault proxies on
 * both downstream links. One instance is shared by the suite; Transactions can be restarted.
 */
final class Kernel implements AutoCloseable {

    // Synthetic, local-only credentials.
    static final String TRANSACTIONS = "synthetic-transactions-token";
    static final String CASHIER = "synthetic-cashier-token";
    static final String CASINO = "synthetic-casino-token";
    static final String REVERSER = "synthetic-reverser-token";
    static final String RECONCILIATION_WALLET = "synthetic-reconciliation-wallet-token";
    static final String RECONCILIATION_FREEZE = "synthetic-reconciliation-freeze-token";
    static final String RECONCILIATION_LEDGER = "synthetic-reconciliation-ledger-token";
    static final String RECONCILIATION_TRANSACTIONS = "synthetic-reconciliation-transactions-token";
    static final String OPERATIONS = "synthetic-operations-token";
    static final String PLAYER_ACCOUNT = "synthetic-player-account-token";
    static final String OTHER_TENANT_CASINO = "synthetic-other-tenant-casino-token";
    // Maker and checker credentials exist only here; the shipped configuration grants them to nobody.
    static final String RELEASE_MAKER = "synthetic-release-maker-token";
    static final String RELEASE_CHECKER = "synthetic-release-checker-token";
    static final String RECOVERY_MAKER = "synthetic-recovery-maker-token";
    static final String RECOVERY_CHECKER = "synthetic-recovery-checker-token";
    // May send recorded steps again and quarantine after a restore. The shipped configuration grants it to nobody.
    static final String RESTORE_OPERATOR = "synthetic-restore-operator-token";
    // The same, and also across every tenant and book: reassertion of the whole deployment needs its own permission.
    static final String RESTORE_ALL_OPERATOR = "synthetic-restore-all-operator-token";
    // May record the governed lift of a quarantine (ADR-021) and read its status. The shipped configuration grants
    // money:restore:lift to nobody: this credential exists only for the drill and the tests of the sandbox.
    static final String LIFT_OPERATOR = "synthetic-lift-operator-token";
    /** Reads quarantine status, but only in the other scope. */
    static final String LIFT_READER_OTHER = "synthetic-lift-reader-other-token";

    private static final String DB_HOST = System.getenv().getOrDefault("EBENYRA_TEST_DB_HOST", "localhost");

    /** Set by a test that starts services with further settings of its own; null means none. */
    static volatile Function<String, List<String>> extraArguments;

    /** Set by a test that runs the services against the real control plane; null means the stand-in. */
    static volatile Function<String, List<String>> recoveryArguments;

    /** The epoch that a stand-in sender puts on a command; a test with the real control plane sets it. */
    static volatile LongSupplier recoveryEpoch;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    final ConfigurableApplicationContext wallet;
    final ConfigurableApplicationContext ledger;
    final FaultProxy walletLink;
    final FaultProxy ledgerLink;
    ConfigurableApplicationContext transactions;

    final UUID tenant = UUID.randomUUID();
    final UUID book = UUID.randomUUID();
    final UUID otherTenant = UUID.randomUUID();
    final UUID otherBook = UUID.randomUUID();

    private String bothScopes() {
        return tenant + "/" + book + "," + otherTenant + "/" + otherBook;
    }

    private List<String> testCaller(String name, String token, String permissions) {
        String prefix = "--ebenyra.auth.callers." + name;
        return List.of(
                prefix + ".token-sha256=" + sha(token),
                prefix + ".permissions=" + permissions,
                prefix + ".scopes=" + bothScopes());
    }

    private static String[] concat(List<List<String>> groups) {
        return groups.stream().flatMap(List::stream).toArray(String[]::new);
    }

    record Response(int status, JsonNode body) {
        String text(String field) {
            JsonNode node = body.get(field);
            return node == null || node.isNull() ? null : node.asString();
        }

        UUID id(String field) {
            return UUID.fromString(text(field));
        }
    }

    record Balance(String available, String held) {}

    /** Set while Transactions runs as a child process instead of in this JVM. */
    URI transactionsElsewhere;

    private String[] walletArguments() {
        return concat(List.of(
                List.of(
                        "--EBENYRA_CALLER_TRANSACTIONS_SHA256=" + sha(TRANSACTIONS),
                        "--EBENYRA_CALLER_RECONCILIATION_SHA256=" + sha(RECONCILIATION_WALLET),
                        "--EBENYRA_CALLER_RECONCILIATION_FREEZE_SHA256=" + sha(RECONCILIATION_FREEZE),
                        "--EBENYRA_CALLER_RECONCILIATION_FREEZE_SCOPES=" + bothScopes(),
                        "--EBENYRA_CALLER_PLAYER_ACCOUNT_SHA256=" + sha(PLAYER_ACCOUNT),
                        "--EBENYRA_CALLER_PLAYER_ACCOUNT_SCOPES=" + bothScopes()),
                testCaller("release-maker", RELEASE_MAKER, "wallet:unfreeze:request"),
                testCaller("release-checker", RELEASE_CHECKER, "wallet:unfreeze:approve")));
    }

    private static String[] ledgerArguments() {
        return new String[] {
            "--EBENYRA_CALLER_TRANSACTIONS_SHA256=" + sha(TRANSACTIONS),
            "--EBENYRA_CALLER_RECONCILIATION_SHA256=" + sha(RECONCILIATION_LEDGER)
        };
    }

    /** Another instance of the Wallet or the Ledger as its own process, over the same database. */
    ChildProcess startOwnerChild(String service, String... overrides) {
        String[] arguments = service.equals("wallet") ? walletArguments() : ledgerArguments();
        return ChildProcess.start(service, overridden(arguments(service, arguments), overrides));
    }

    ChildProcess startTransactionsChild(String... overrides) {
        ChildProcess child = ChildProcess.start(
                "transactions", overridden(arguments("transactions", transactionsArguments()), overrides));
        transactionsElsewhere = child.uri();
        return child;
    }

    URI transactionsUri() {
        return transactionsElsewhere != null ? transactionsElsewhere : url(transactions);
    }

    /** A repeated command line property would be joined, so an override replaces its default. */
    private static List<String> overridden(List<String> defaults, String... overrides) {
        List<String> arguments = new ArrayList<>(defaults);
        for (String override : overrides) {
            String name = override.substring(0, override.indexOf('=') + 1);
            arguments.removeIf(argument -> argument.startsWith(name));
            arguments.add(override);
        }
        return arguments;
    }

    Kernel() throws IOException {
        this.wallet = start(WalletApplication.builder(), "wallet", walletArguments());
        this.ledger = start(LedgerApplication.builder(), "ledger", ledgerArguments());
        this.walletLink = new FaultProxy(url(wallet));
        this.ledgerLink = new FaultProxy(url(ledger));
        startTransactions();
    }

    /** A Wallet with one extra caller, to prove the startup rules for credentials. */
    static ConfigurableApplicationContext startWalletWithCaller(String name, String permissions, boolean allScopes) {
        String prefix = "--ebenyra.auth.callers." + name;
        UUID scopeId = UUID.randomUUID();
        String scopes = scopeId + "/" + scopeId;
        return start(
                WalletApplication.builder(),
                "wallet",
                "--EBENYRA_CALLER_TRANSACTIONS_SHA256=" + sha(TRANSACTIONS),
                "--EBENYRA_CALLER_RECONCILIATION_SHA256=" + sha(RECONCILIATION_WALLET),
                "--EBENYRA_CALLER_RECONCILIATION_FREEZE_SHA256=" + sha(RECONCILIATION_FREEZE),
                "--EBENYRA_CALLER_RECONCILIATION_FREEZE_SCOPES=" + scopes,
                "--EBENYRA_CALLER_PLAYER_ACCOUNT_SHA256=" + sha(PLAYER_ACCOUNT),
                "--EBENYRA_CALLER_PLAYER_ACCOUNT_SCOPES=" + scopes,
                prefix + ".token-sha256=" + sha("synthetic-" + name + "-token"),
                prefix + ".permissions=" + permissions,
                allScopes ? prefix + ".all-scopes=true" : prefix + ".scopes=" + scopes);
    }

    static String jdbcUrl(String service) {
        return "jdbc:postgresql://" + DB_HOST + ":5432/db_" + service;
    }

    /** The superuser of the disposable test cluster, for what only an operator can do. */
    static Connection administrator() throws SQLException {
        return DriverManager.getConnection(
                "jdbc:postgresql://" + DB_HOST + ":5432/postgres", bounded("sandbox_admin", "sandbox-admin-synthetic"));
    }

    /**
     * Credentials with bounds for a connection that only a test opens: it can not wait for a server or a statement
     * without end. These are not the settings of the services, whose connections keep the URL and the options that
     * they are configured with.
     */
    private static Properties bounded(String user, String password) {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        // Seconds. The statement is bounded first, so that the server answers with its own error before the socket
        // does.
        properties.setProperty("connectTimeout", "10");
        properties.setProperty("socketTimeout", "120");
        properties.setProperty("options", "-c statement_timeout=90000");
        return properties;
    }

    /**
     * Gives a raw transaction the admission that the use cases of a service give theirs, in the
     * epoch of the gate it is connected to. Without it the triggers refuse every write.
     */
    static void admit(Connection connection, String mode) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text || ':"
                    + mode + "', true)");
        }
    }

    /** Opens a raw connection as the runtime or owner role of a service. */
    static Connection connect(String database, String role) throws SQLException {
        String[] parts = role.split("_", 2);
        return DriverManager.getConnection(jdbcUrl(database), bounded(role, parts[0] + "-" + parts[1] + "-synthetic"));
    }

    /** Opens a raw connection to the maintenance database of the cluster as a cluster-level role. */
    static Connection connectCluster(String role) throws SQLException {
        String[] parts = role.split("_", 2);
        return DriverManager.getConnection(
                "jdbc:postgresql://" + DB_HOST + ":5432/postgres",
                bounded(role, parts[0] + "-" + parts[1] + "-synthetic"));
    }

    private static ConfigurableApplicationContext start(
            SpringApplicationBuilder builder, String service, String... extra) {
        return builder.run(arguments(service, extra).toArray(String[]::new));
    }

    private static List<String> arguments(String service, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--logging.level.com.ebenyra=INFO",
                "--spring.main.banner-mode=off",
                // Several applications share this JVM.
                "--spring.jmx.enabled=false",
                "--EBENYRA_TRANSPORT_INSECURE_ALLOWED=true",
                "--EBENYRA_DB_URL=" + jdbcUrl(service),
                "--EBENYRA_DB_APP_PASSWORD=" + service + "-app-synthetic",
                "--EBENYRA_DB_OWNER_PASSWORD=" + service + "-owner-synthetic",
                // The gate role has its own pool; the services refuse to start without it.
                "--EBENYRA_DB_GATE_PASSWORD=" + service + "-gate-synthetic"));
        // Every service leases its recovery state from the stand-in control plane, or from the real one
        // when a test says so, and verifies it either way.
        Function<String, List<String>> real = recoveryArguments;
        args.addAll(
                real != null ? real.apply(service) : TestControlPlane.shared().arguments(service));
        args.addAll(Arrays.asList(extra));
        Function<String, List<String>> further = extraArguments;
        if (further != null) {
            args.addAll(further.apply(service));
        }
        return args;
    }

    /** Reads Ledger and Wallet through the fault proxies so that outages can be injected. */
    ConfigurableApplicationContext startReconciliation(String... additional) {
        List<String> args = new ArrayList<>(List.of(
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + bothScopes(),
                "--EBENYRA_WALLET_URL=" + walletLink.uri(),
                "--EBENYRA_LEDGER_URL=" + ledgerLink.uri(),
                "--EBENYRA_TRANSACTIONS_URL=" + url(transactions),
                "--EBENYRA_WALLET_TOKEN=" + RECONCILIATION_WALLET,
                "--EBENYRA_WALLET_FREEZE_TOKEN=" + RECONCILIATION_FREEZE,
                "--EBENYRA_LEDGER_TOKEN=" + RECONCILIATION_LEDGER,
                "--EBENYRA_TRANSACTIONS_TOKEN=" + RECONCILIATION_TRANSACTIONS,
                // Tiny pages, so that every test also exercises pagination.
                "--ebenyra.reconciliation.page-size=2"));
        // Additional settings must not repeat one above: Spring joins the values of a repeated argument.
        args.addAll(List.of(additional));
        return start(ReconciliationApplication.builder(), "reconciliation", args.toArray(String[]::new));
    }

    void startTransactions(String... overrides) {
        startTransactions(TransactionsApplication.builder().sources(SyntheticGuard.class), overrides);
    }

    /** The artifact exactly as shipped: no stand-in for the protection services. */
    void startTransactionsAsShipped() {
        startTransactions(TransactionsApplication.builder());
    }

    private void startTransactions(SpringApplicationBuilder builder, String... overrides) {
        List<String> args = overridden(Arrays.asList(transactionsArguments()), overrides);
        transactions = start(builder, "transactions", args.toArray(String[]::new));
        transactionsElsewhere = null;
    }

    private String[] transactionsArguments() {
        List<String> args = new ArrayList<>(List.of(
                "--EBENYRA_CALLER_CASINO_ADAPTER_SHA256=" + sha(CASINO),
                "--EBENYRA_CALLER_RECONCILIATION_SHA256=" + sha(RECONCILIATION_TRANSACTIONS),
                "--EBENYRA_CALLER_CASHIER_SHA256=" + sha(CASHIER),
                "--EBENYRA_CALLER_CASINO_ADAPTER_SCOPES=" + bothScopes(),
                "--EBENYRA_CALLER_CASHIER_SCOPES=" + bothScopes(),
                "--ebenyra.auth.callers.reversal-test.scopes=" + bothScopes(),
                "--ebenyra.auth.callers.other-casino.token-sha256=" + sha(OTHER_TENANT_CASINO),
                "--ebenyra.auth.callers.other-casino.permissions=money:read,money:reserve:CASINO",
                "--ebenyra.auth.callers.other-casino.scopes=" + otherTenant + "/" + otherBook,
                "--ebenyra.auth.callers.reversal-test.token-sha256=" + sha(REVERSER),
                "--ebenyra.auth.callers.reversal-test.permissions=money:read,money:reserve:CASINO,money:reverse",
                "--EBENYRA_MAX_OPERATION_XTS=10000.00",
                "--EBENYRA_WALLET_URL=" + walletLink.uri(),
                "--EBENYRA_WALLET_TOKEN=" + TRANSACTIONS,
                "--EBENYRA_LEDGER_URL=" + ledgerLink.uri(),
                "--EBENYRA_LEDGER_TOKEN=" + TRANSACTIONS,
                "--ebenyra.downstream.read-timeout=2s",
                "--ebenyra.recovery.interval=100ms",
                "--ebenyra.recovery.lease=4s",
                "--ebenyra.recovery.backoff-initial=100ms",
                "--ebenyra.recovery.backoff-max=300ms"));
        args.addAll(testCaller("recovery-maker", RECOVERY_MAKER, "money:recovery:read,money:recovery:request"));
        args.addAll(testCaller("recovery-checker", RECOVERY_CHECKER, "money:recovery:approve"));
        args.addAll(
                testCaller("restore-operator", RESTORE_OPERATOR, "money:restore:reassert,money:restore:quarantine"));
        args.addAll(testCaller(
                "restore-all-operator",
                RESTORE_ALL_OPERATOR,
                "money:restore:reassert,money:restore:reassert:all,money:restore:quarantine"));
        args.addAll(testCaller("lift-operator", LIFT_OPERATOR, "money:restore:lift,money:recovery:read"));
        String readerOther = "--ebenyra.auth.callers.lift-reader-other";
        args.addAll(List.of(
                readerOther + ".token-sha256=" + sha(LIFT_READER_OTHER),
                readerOther + ".permissions=money:recovery:read",
                readerOther + ".scopes=" + otherTenant + "/" + otherBook));
        return args.toArray(String[]::new);
    }

    static String sha(String token) {
        return HexFormat.of().formatHex(Digests.sha256(token.getBytes(StandardCharsets.UTF_8)));
    }

    static URI url(ConfigurableApplicationContext context) {
        return URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
    }

    // ---- HTTP helpers ----

    /**
     * A command carries the recovery epoch that its sender holds, as Transactions sends it to the
     * owners. Tests that stand in for the sender send the epoch of the control plane.
     */
    Response post(URI base, String token, String path, Object body) {
        return post(
                base,
                token,
                path,
                body,
                Map.of(
                        "Ebenyra-Recovery-Epoch",
                        Long.toString(
                                recoveryEpoch != null
                                        ? recoveryEpoch.getAsLong()
                                        : TestControlPlane.shared().epoch())));
    }

    Response post(URI base, String token, String path, Object body, Map<String, String> headers) {
        String payload = body instanceof String raw ? raw : json.writeValueAsString(body);
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        headers.forEach(request::header);
        return send(request, token);
    }

    Response get(URI base, String token, String path) {
        return send(HttpRequest.newBuilder(base.resolve(path)).GET(), token);
    }

    private Response send(HttpRequest.Builder request, String token) {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response =
                    http.send(request.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), json.readTree(response.body()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    Map<String, Object> body(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("tenantId", tenant);
        map.put("bookId", book);
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    String scopeQuery() {
        return "?tenantId=" + tenant + "&bookId=" + book;
    }

    /** A well-formed intent fingerprint for a journal that a test posts directly. */
    static final String SYNTHETIC_INTENT = "5".repeat(64);

    static String key() {
        return "key-" + UUID.randomUUID();
    }

    // ---- Domain helpers ----

    UUID openWallet() {
        Response response = post(
                url(wallet),
                PLAYER_ACCOUNT,
                "/internal/v1/wallets",
                body("playerRef", UUID.randomUUID(), "currency", "XTS"));
        assertThat(response.status()).isEqualTo(200);
        return response.id("walletId");
    }

    /**
     * A funded wallet of the second scope (the other tenant and book): rows of a second scope in the Wallet, the Ledger
     * and Transactions, made through the same endpoints as the first one.
     */
    UUID fundedWalletInOtherScope(String amount) {
        Response opened = post(
                url(wallet),
                PLAYER_ACCOUNT,
                "/internal/v1/wallets",
                body("tenantId", otherTenant, "bookId", otherBook, "playerRef", UUID.randomUUID(), "currency", "XTS"));
        assertThat(opened.status()).as(opened.body().toString()).isEqualTo(200);
        UUID id = opened.id("walletId");
        succeeded(money(
                CASHIER,
                "/deposits",
                body(
                        "tenantId",
                        otherTenant,
                        "bookId",
                        otherBook,
                        "idempotencyKey",
                        key(),
                        "walletId",
                        id,
                        "amount",
                        amount,
                        "currency",
                        "XTS")));
        return id;
    }

    UUID fundedWallet(String amount) {
        UUID id = openWallet();
        succeeded(deposit(id, amount, key()));
        return id;
    }

    Response money(String token, String path, Map<String, Object> body) {
        return post(transactionsUri(), token, "/v1/money" + path, body);
    }

    Response deposit(UUID walletId, String amount, String key) {
        return money(
                CASHIER,
                "/deposits",
                body("idempotencyKey", key, "walletId", walletId, "amount", amount, "currency", "XTS"));
    }

    Response reserve(String token, UUID walletId, String product, String amount, String key) {
        return money(
                token,
                "/reservations",
                body(
                        "idempotencyKey",
                        key,
                        "walletId",
                        walletId,
                        "product",
                        product,
                        "amount",
                        amount,
                        "currency",
                        "XTS"));
    }

    UUID reserved(UUID walletId, String amount) {
        return succeeded(reserve(CASINO, walletId, "CASINO", amount, key())).id("reservationId");
    }

    Response win(String token, UUID reservation, String grossReturn, String key) {
        return money(
                token,
                "/reservations/" + reservation + "/win",
                body("idempotencyKey", key, "grossReturn", grossReturn, "currency", "XTS"));
    }

    Response loss(String token, UUID reservation, String amount, String key) {
        return money(
                token,
                "/reservations/" + reservation + "/loss",
                body("idempotencyKey", key, "lossAmount", amount, "currency", "XTS"));
    }

    Response cancel(String token, UUID reservation, String key) {
        return money(token, "/reservations/" + reservation + "/cancellation", body("idempotencyKey", key));
    }

    Response payout(UUID reservation, String key) {
        return money(CASHIER, "/reservations/" + reservation + "/payout-confirmation", body("idempotencyKey", key));
    }

    Response reverse(String token, UUID operationId, String key) {
        return money(
                token,
                "/operations/" + operationId + "/reversal",
                body("idempotencyKey", key, "reason", "synthetic correction"));
    }

    Response operation(String token, UUID operationId) {
        return get(transactionsUri(), token, "/v1/money/operations/" + operationId + scopeQuery());
    }

    static Response succeeded(Response response) {
        assertThat(response.body().toString()).contains("\"status\":\"SUCCEEDED\"");
        assertThat(response.status()).isEqualTo(200);
        return response;
    }

    static Response pending(Response response) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(202);
        assertThat(response.text("status")).isEqualTo("PENDING");
        return response;
    }

    Response awaitStatus(String token, UUID operationId, String status) {
        return await(() -> operation(token, operationId), r -> status.equals(r.text("status")));
    }

    /** How long a condition is waited for. */
    static final Duration AWAIT = Duration.ofSeconds(30);

    /**
     * Waits until the value satisfies the condition. The deadline is read from the monotonic clock, and every call of
     * the supplier is bounded by the time that is left, so that a call that never returns (a socket without an answer, a
     * lock that is never released) fails the wait at the deadline and not the build much later. A supplier that throws
     * fails the wait at once with what it threw. The failure says how many times it asked, for how long, and what the
     * last answer was. Nothing is retried blindly: the condition is the one that the caller states, and it is asked
     * again only until it holds.
     */
    static <T> T await(Supplier<T> supplier, java.util.function.Predicate<T> done) {
        return await(AWAIT, supplier, done);
    }

    static <T> T await(Duration timeout, Supplier<T> supplier, java.util.function.Predicate<T> done) {
        long started = System.nanoTime();
        long deadline = started + timeout.toNanos();
        int attempts = 0;
        T last = null;
        boolean answered = false;
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError(timedOut(timeout, attempts, started, answered, last, "the deadline passed"));
            }
            attempts++;
            FutureTask<T> call = new FutureTask<>(supplier::get);
            Thread.ofVirtual().name("await-" + attempts).start(call);
            try {
                last = call.get(remaining, TimeUnit.NANOSECONDS);
                answered = true;
            } catch (TimeoutException e) {
                call.cancel(true);
                throw new AssertionError(timedOut(
                        timeout,
                        attempts,
                        started,
                        answered,
                        last,
                        "attempt " + attempts + " did not return within the time that was left"));
            } catch (ExecutionException e) {
                Throwable failure = e.getCause();
                if (failure instanceof Error error) {
                    throw error;
                }
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException(failure);
            } catch (InterruptedException e) {
                call.cancel(true);
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            if (done.test(last)) {
                return last;
            }
            long pause = Math.min(TimeUnit.MILLISECONDS.toNanos(50), deadline - System.nanoTime());
            if (pause > 0) {
                try {
                    TimeUnit.NANOSECONDS.sleep(pause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    private static String timedOut(
            Duration timeout, int attempts, long started, boolean answered, Object last, String why) {
        return "timed out after " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + " ms of "
                + timeout.toMillis() + " ms and " + attempts + " attempts (" + why + "); last value "
                + (answered ? String.valueOf(last) : "none: no attempt returned");
    }

    Balance balance(UUID walletId) {
        Response response = get(url(wallet), TRANSACTIONS, "/internal/v1/wallets/" + walletId + scopeQuery());
        assertThat(response.status()).isEqualTo(200);
        return new Balance(response.text("available"), response.text("held"));
    }

    String ledgerPosition(UUID walletId) {
        return get(
                        url(ledger),
                        TRANSACTIONS,
                        "/internal/v1/positions/player-cash/" + walletId + scopeQuery() + "&currency=XTS")
                .text("balance");
    }

    /** ADR-017: once nothing is in flight, the liability position equals available plus held. */
    void assertReconciled(UUID walletId) {
        Balance balance = balance(walletId);
        assertThat(new java.math.BigDecimal(ledgerPosition(walletId)))
                .as("ledger position for wallet %s with %s", walletId, balance)
                .isEqualByComparingTo(
                        new java.math.BigDecimal(balance.available()).add(new java.math.BigDecimal(balance.held())));
    }

    long count(String database, String sql, Object... parameters) {
        try (Connection connection = connect(database, database + "_owner");
                var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    long journalsFor(UUID operationId) {
        return count("ledger", "SELECT count(*) FROM journal WHERE operation_id = ?", operationId);
    }

    long movementsFor(UUID operationId) {
        return count("wallet", "SELECT count(*) FROM wallet_movement WHERE operation_id = ?", operationId);
    }

    @Override
    public void close() {
        transactions.close();
        walletLink.close();
        ledgerLink.close();
        wallet.close();
        ledger.close();
        http.close();
    }
}
