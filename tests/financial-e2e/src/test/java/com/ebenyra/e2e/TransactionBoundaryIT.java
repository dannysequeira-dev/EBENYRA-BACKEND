package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork;
import com.ebenyra.infrastructure.outbox.Outbox;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.platform.TransportProperties;
import com.ebenyra.infrastructure.recoveryadmission.GateView;
import com.ebenyra.reconciliation.adapter.out.http.HttpSources;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import com.ebenyra.transactions.integration.http.HttpSagaSteps;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * No remote call happens inside a database transaction (ADR-002). The transactions here are real
 * ones against PostgreSQL, and the remote side is a server that records every request it receives,
 * so a refusal is proven to happen before anything leaves the process.
 */
class TransactionBoundaryIT {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID WALLET = UUID.randomUUID();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    /** The recovery epoch that each request carried, or null. */
    private static final List<String> EPOCHS = new CopyOnWriteArrayList<>();

    private static HttpServer server;
    private static JdbcClient jdbc;
    private static UnitOfWork transaction;
    private static HttpSagaSteps steps;
    private static HttpSources sources;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            REQUESTS.add(
                    exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            EPOCHS.add(String.valueOf(exchange.getRequestHeaders().getFirst("Ebenyra-Recovery-Epoch")));
            // One answer that every reader accepts.
            byte[] body = ("{\"status\":\"APPLIED\",\"movementId\":\"" + UUID.randomUUID() + "\",\"journalId\":\""
                            + UUID.randomUUID() + "\",\"currency\":\"XTS\",\"version\":1,\"available\":\"0.00\","
                            + "\"held\":\"0.00\",\"movements\":[],\"walletIds\":[],\"journals\":[],"
                            + "\"references\":[],\"operationIds\":[],\"blockedOperationIds\":[],\"holds\":[],"
                            + "\"reservations\":[],\"reversalOperationIds\":[]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        DriverManagerDataSource database = new DriverManagerDataSource(
                Kernel.jdbcUrl("transactions"), "transactions_app", "transactions-app-synthetic");
        jdbc = JdbcClient.create(database);
        transaction = new SpringUnitOfWork(new DataSourceTransactionManager(database), null);
        TransportPolicy transport =
                new TransportPolicy(new TransportProperties(true, null), new MockEnvironment(), null);
        Duration timeout = Duration.ofSeconds(5);
        JsonMapper json = JsonMapper.builder().build();
        steps = new HttpSagaSteps(
                url,
                "token",
                url,
                "token",
                timeout,
                timeout,
                RestClient.builder(),
                json,
                transport,
                FenceSupport.monitor(
                        "transactions",
                        () -> new GateView.State(TestControlPlane.shared().epoch(), "OPEN", 0),
                        true));
        sources = new HttpSources(
                url,
                "token",
                "freeze-token",
                url,
                "token",
                url,
                "token",
                timeout,
                timeout,
                10,
                RestClient.builder(),
                transport);
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @BeforeEach
    void forgetRequests() {
        REQUESTS.clear();
        EPOCHS.clear();
    }

    /** An operation standing at the given step. */
    private static MoneyOperation at(OperationType type, Step step) {
        return new MoneyOperation(
                UUID.randomUUID(),
                SCOPE,
                "caller",
                type,
                "idempotency",
                "hash",
                WALLET,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Product.CASINO,
                CurrencyUnit.XTS,
                100,
                100,
                type == OperationType.REVERSE ? 250 : 0,
                UUID.randomUUID(),
                step,
                com.ebenyra.transactions.domain.core.valueobjects.OperationStatus.PENDING,
                null,
                false,
                0,
                1);
    }

    private static Named<MoneyOperation> step(OperationType type, Step step) {
        return Named.of(type + " " + step, at(type, step));
    }

    static Stream<Named<MoneyOperation>> everySagaCommand() {
        return Stream.of(
                step(OperationType.DEPOSIT, Step.WALLET_VERIFY),
                step(OperationType.RESERVE, Step.WALLET_HOLD),
                step(OperationType.FINALIZE_WIN, Step.WALLET_BIND),
                step(OperationType.DEPOSIT, Step.LEDGER_POST),
                step(OperationType.REVERSE, Step.LEDGER_REVERSE),
                step(OperationType.REVERSE, Step.WALLET_CAPTURE),
                step(OperationType.DEPOSIT, Step.WALLET_CREDIT),
                step(OperationType.CANCEL, Step.WALLET_RELEASE));
    }

    private static Named<Consumer<HttpSources>> read(String name, Consumer<HttpSources> call) {
        return Named.of(name, call);
    }

    static Stream<Named<Consumer<HttpSources>>> everySourceCall() {
        return Stream.of(
                read("wallet listing", source -> source.walletIds(SCOPE)),
                read("wallet snapshot", source -> source.read(SCOPE, WALLET)),
                read("wallet version", source -> source.version(SCOPE, WALLET)),
                read("ledger journals", source -> source.journals(SCOPE, WALLET, CurrencyUnit.XTS)),
                read("ledger accounts", source -> source.accounts(SCOPE)),
                read("open operations", source -> source.open(SCOPE, WALLET)),
                read("wallet obligations", source -> source.obligations(SCOPE, WALLET, CurrencyUnit.XTS)),
                read("wallet holds", source -> source.holds(SCOPE, WALLET, CurrencyUnit.XTS)),
                read("wallet freeze", source -> source.freeze(SCOPE, WALLET, "synthetic")));
    }

    /** Runs a call inside a transaction that is proven open by using the database first. */
    private static <T> T inside(Supplier<T> call) {
        return transaction.call(() -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .isTrue();
            assertThat(jdbc.sql("SELECT 1").query(Integer.class).single()).isOne();
            return call.get();
        });
    }

    @ParameterizedTest
    @MethodSource("everySagaCommand")
    void aSagaStepInsideATransactionIsRefusedBeforeAnythingIsSent(MoneyOperation operation) {
        assertThatThrownBy(() -> inside(() -> steps.execute(operation, operation.command())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inside a database transaction");

        assertThat(REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("everySagaCommand")
    void aSagaStepOutsideATransactionSendsExactlyOneRequest(MoneyOperation operation) {
        StepResult result = steps.execute(operation, operation.command());

        assertThat(result).isInstanceOf(StepResult.Applied.class);
        assertThat(REQUESTS).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("everySagaCommand")
    void everyEffectCarriesTheEpochOfTheLeaseAndAReadCarriesNone(MoneyOperation operation) {
        steps.execute(operation, operation.command());

        boolean read = operation.step() == Step.WALLET_VERIFY;
        assertThat(EPOCHS)
                .singleElement()
                .isEqualTo(
                        read ? "null" : Long.toString(TestControlPlane.shared().epoch()));
    }

    @ParameterizedTest
    @MethodSource("everySourceCall")
    void aSourceCallInsideATransactionIsRefusedBeforeAnythingIsSent(Consumer<HttpSources> call) {
        assertThatThrownBy(() -> inside(() -> {
                    call.accept(sources);
                    return null;
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inside a database transaction");

        assertThat(REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("everySourceCall")
    void aSourceCallOutsideATransactionReachesTheSource(Consumer<HttpSources> call) {
        call.accept(sources);

        assertThat(REQUESTS).hasSize(1);
    }

    @Test
    void readOnlyAndSnapshotTransactionsAreRefusedTooAndTheThreadIsFreeAfterwards() {
        MoneyOperation operation = at(OperationType.RESERVE, Step.WALLET_HOLD);

        assertThatThrownBy(() -> transaction.readOnly(() -> steps.execute(operation, operation.command())))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> transaction.snapshot(() -> sources.walletIds(SCOPE)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(REQUESTS).isEmpty();

        steps.execute(operation, operation.command());
        sources.walletIds(SCOPE);
        assertThat(REQUESTS).hasSize(2);
    }

    /** The inverse boundary: a fact exists only with the state change it describes. */
    @Test
    void anOutboxAppendOutsideATransactionIsRefused() {
        Outbox outbox = new Outbox(jdbc, JsonMapper.builder().build(), "synthetic");

        assertThatThrownBy(() -> outbox.append(SCOPE, "Fact", "Aggregate", UUID.randomUUID(), 1, Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }
}
