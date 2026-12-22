package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.dataaccess.SpringUnitOfWork;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.infrastructure.recoveryadmission.FenceProperties;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.QuarantineLifts;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.services.QuarantineLiftServiceImpl;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * The sandbox of the lift admission tests (T10.2): the real control plane, the four services and PostgreSQL, with a
 * quarantine of an operation that completed by its own intent and a lift authorized by the two authorities in a later
 * incident (B). Shared by {@code QuarantineLiftAdmissionRaceIT} and {@code QuarantineLiftAdmissionIT}, which cannot share a
 * sandbox: the first replaces the epoch and so ends the authorization of B, the second needs it.
 */
final class LiftSandbox {

    private LiftSandbox() {}

    static RealControlPlane real;
    static Kernel kernel;
    static ConfigurableApplicationContext reconciliation;
    static URI control;
    static LaterIncident flow;

    static UUID wallet;
    static String finding;
    static UUID second;
    static long epochB;
    static LiftProof proofB;
    static Scope scope;
    static FenceMonitor monitor;
    static Kernel.Balance balance;
    static String ledger;
    static long operationsBefore;
    static long reservationsBefore;
    static long holdsBefore;
    static String walletStatus;

    static void open() throws Exception {
        real = RealControlPlane.start();
        kernel = real.kernel;
        control = Kernel.url(real.control);
        reconciliation = kernel.startReconciliation();
        flow = new LaterIncident(real, () -> reconciliation);
        RealControlPlane.run("open", real.keys(), control.toString());
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
        setUpAQuarantineThatIsResolvedByItsOwnIntent();
    }

    static void close() throws Exception {
        try {
            reconciliation.close();
        } finally {
            real.close();
        }
    }

    /** As {@code QuarantineLiftEndToEndIT}: Transactions forgets a deposit; incident A quarantines it; B authorizes. */
    static void setUpAQuarantineThatIsResolvedByItsOwnIntent() throws Exception {
        wallet = kernel.fundedWallet("100.00");
        reconciliation.close();
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        String depositKey = key();
        UUID forgotten = succeeded(kernel.deposit(wallet, "25.00", depositKey)).id("operationId");
        String intent = Databases.value("ledger", "SELECT intent_hash FROM journal WHERE operation_id = ?", forgotten);
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        reconciliation = kernel.startReconciliation();
        for (String service : RealControlPlane.FINANCIAL) {
            Kernel.await(() -> RealControlPlane.gate(service), gate -> gate.equals("1|OPEN"));
        }
        UUID first = flow.reconciling("regression: the first incident finds an operation that Transactions forgot");
        Response run = flow.recoveryRun(first);
        assertThat(run.status()).as(run.body().toString()).isEqualTo(200);
        List<String> findings = kernel.get(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/discrepancies" + kernel.scopeQuery() + "&limit=500")
                .body()
                .get("discrepancies")
                .valueStream()
                .filter(node -> wallet.toString().equals(node.get("walletId").asString()))
                .filter(node -> node.get("kind").asString().equals("UNKNOWN_OPERATION"))
                .map((JsonNode node) -> node.get("discrepancyId").asString())
                .toList();
        assertThat(findings).isNotEmpty();
        Response quarantined = kernel.post(
                kernel.transactionsUri(),
                Kernel.RESTORE_OPERATOR,
                "/v1/money/restore/quarantine",
                kernel.body(
                        "incidentId",
                        first,
                        "findings",
                        findings.stream()
                                .map(id -> Map.<String, Object>of(
                                        "findingId", id,
                                        "category", "OPERATION",
                                        "subject", forgotten,
                                        "expectedOperation", forgotten,
                                        "intentHash", intent))
                                .toList()));
        assertThat(quarantined.status()).as(quarantined.body().toString()).isEqualTo(200);
        finding = findings.getFirst();
        flow.advance(first, "AWAITING_AUTHORIZATION");
        flow.reopen(first);
        Response retried =
                Kernel.await(() -> kernel.deposit(wallet, "25.00", depositKey), answer -> answer.status() != 503);
        assertThat(retried.text("status")).as(retried.body().toString()).isEqualTo("SUCCEEDED");

        second = flow.reconciling("regression: the second incident reconciles after the operation completed");
        epochB = Long.parseLong(flow.state("epoch"));
        Response later = flow.recoveryRun(second);
        assertThat(later.body().get("run").get("status").asString()).isEqualTo("PASSED");
        proofB = proofOf(flow.authorizedLift(second, finding));
        scope = new Scope(kernel.tenant, kernel.book);
        monitor = kernel.transactions.getBean(FenceMonitor.class);

        balance = kernel.balance(wallet);
        ledger = kernel.ledgerPosition(wallet);
        operationsBefore = kernel.count("transactions", "SELECT count(*) FROM money_operation");
        reservationsBefore = kernel.count("transactions", "SELECT count(*) FROM reservation");
        holdsBefore = kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet);
        walletStatus = Databases.value("wallet", "SELECT status FROM wallet_account WHERE id = ?", wallet);
    }

    /** Delegates to the real gate; runs the hook once after the advisory epoch read; records what was admitted. */
    static final class HookedGate implements AdmissionGate {
        private final AdmissionGate delegate;
        private final AtomicReference<Runnable> hook = new AtomicReference<>();
        final AtomicReference<AdmittedContext> admitted = new AtomicReference<>();
        final AtomicReference<String> refusal = new AtomicReference<>();
        final AtomicInteger admissions = new AtomicInteger();

        HookedGate(AdmissionGate delegate) {
            this.delegate = delegate;
        }

        void armAfterEpochRead(Runnable action) {
            hook.set(action);
        }

        @Override
        public AdmittedContext admit(AdmissionMode mode) {
            admissions.incrementAndGet();
            try {
                AdmittedContext context = delegate.admit(mode);
                admitted.set(context);
                return context;
            } catch (Problem refused) {
                refusal.set(refused.code());
                throw refused;
            }
        }

        @Override
        public long currentEpoch() {
            long epoch = delegate.currentEpoch();
            Runnable action = hook.getAndSet(null);
            if (action != null) {
                action.run();
            }
            return epoch;
        }

        @Override
        public String currentIncident() {
            return delegate.currentIncident();
        }
    }

    /** The real evidence port, observed: whether it is ever called inside a transaction, and an interruption on demand. */
    static final class ObservedEvidence implements RecoveryControlEvidence {
        private final RecoveryControlEvidence delegate;
        final List<Boolean> insideTransaction = new CopyOnWriteArrayList<>();
        final AtomicInteger interruptions = new AtomicInteger();

        ObservedEvidence(RecoveryControlEvidence delegate) {
            this.delegate = delegate;
        }

        @Override
        public Receipt submit(UUID incidentId, byte[] statement) {
            insideTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
            if (interruptions.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                return new Receipt(false, "UNREACHABLE");
            }
            return delegate.submit(incidentId, statement);
        }
    }

    static QuarantineLiftServiceImpl service(HookedGate gate, RecoveryControlEvidence evidence) {
        ConfigurableApplicationContext transactions = kernel.transactions;
        return new QuarantineLiftServiceImpl(
                transactions.getBean(Quarantines.class),
                transactions.getBean(QuarantineLifts.class),
                transactions.getBean(MoneyOperations.class),
                transactions.getBean(Reservations.class),
                evidence,
                gate,
                // The real unit of work over the observed gate, so that the admission itself is observed.
                new SpringUnitOfWork(transactions.getBean(PlatformTransactionManager.class), gate),
                new QuarantineLiftServiceImpl.Trust(
                        transactions.getBean(FenceProperties.class).policy(),
                        transactions.getBean(FenceProperties.class).stateKey()),
                Clock.systemUTC());
    }

    static LiftProof proofOf(Response authorized) {
        return kernel.json.convertValue(authorized.body(), LiftProof.class);
    }

    static Problem refusal(Runnable call) {
        try {
            call.run();
        } catch (Problem problem) {
            return problem;
        }
        throw new AssertionError("The lift was not refused");
    }

    static long lifts() {
        return kernel.count("transactions", "SELECT count(*) FROM quarantine_lift");
    }
}
