package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.OPERATIONS;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.TRANSACTIONS;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/** Drift detection against the real owners. Drift is created with the core workload credential. */
class ReconciliationIT {

    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
    }

    @AfterAll
    static void stopServices() {
        reconciliation.close();
        kernel.close();
    }

    @AfterEach
    void healLinks() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
    }

    private static Response run() {
        Response response =
                kernel.post(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/runs", kernel.body());
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response;
    }

    private static int number(Response response, String field) {
        return response.body().get(field).asInt();
    }

    private static List<String> findings(UUID wallet) {
        Response response = kernel.get(
                Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/discrepancies" + kernel.scopeQuery());
        List<String> kinds = new ArrayList<>();
        for (JsonNode node : response.body().get("discrepancies")) {
            if (wallet.toString().equals(node.get("walletId").asString())) {
                assertThat(node.get("walletFrozen").asBoolean()).isTrue();
                kinds.add(node.get("kind").asString());
            }
        }
        return kinds;
    }

    /** Each test uses its own scope, so one test's frozen wallet cannot colour another's run. */
    private static void freshScope() throws IOException {
        reconciliation.close();
        kernel.close();
        startServices();
    }

    @Test
    void everyKindOfLegitimateHistoryPasses() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("1000.00");
        succeeded(kernel.win(CASINO, kernel.reserved(wallet, "100.00"), "250.00", key()));
        succeeded(kernel.loss(CASINO, kernel.reserved(wallet, "100.00"), "100.00", key()));
        succeeded(kernel.cancel(CASINO, kernel.reserved(wallet, "100.00"), key()));
        kernel.reserved(wallet, "5.00");
        for (String gross : List.of("300.00", "100.00", "40.00")) {
            // Net-debit, net-zero and net-credit reversals respectively.
            UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                    .id("reservationId");
            UUID win =
                    succeeded(kernel.win(REVERSER, reservation, gross, key())).id("operationId");
            succeeded(kernel.reverse(REVERSER, win, key()));
        }
        kernel.openWallet();

        Response result = run();

        assertThat(result.text("status")).as(result.body().toString()).isEqualTo("PASSED");
        assertThat(number(result, "consistent")).isEqualTo(2);
        assertThat(findings(wallet)).isEmpty();
    }

    @Test
    void workInFlightIsNotReportedAsDrift() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/capture");
        UUID operation =
                pending(kernel.win(CASINO, reservation, "250.00", key())).id("operationId");

        Response result = run();

        // Not drift, but not shown to agree either: a run with work in flight never passes.
        assertThat(result.text("status")).as(result.body().toString()).isEqualTo("INCONCLUSIVE");
        assertThat(number(result, "inFlight")).isEqualTo(1);
        assertThat(findings(wallet)).isEmpty();
        kernel.walletLink.heal();
        kernel.awaitStatus(CASINO, operation, "SUCCEEDED");
        Response settled = run();
        assertThat(settled.text("status")).isEqualTo("PASSED");
        assertThat(number(settled, "consistent")).isEqualTo(1);
    }

    @Test
    void aBlockedOperationWithNothingJournaledPreventsAPassWithoutFreezing() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        kernel.walletLink.inject(Mode.CONFLICT, "/binding");
        UUID operation =
                pending(kernel.win(CASINO, reservation, "250.00", key())).id("operationId");
        Kernel.await(
                () -> kernel.operation(CASINO, operation),
                r -> r.body().get("recoveryBlocked").asBoolean());
        kernel.walletLink.heal();

        assertThat(run().text("status")).isEqualTo("INCONCLUSIVE");
        assertThat(findings(wallet)).isEmpty();
    }

    /** The win is journaled and the Wallet will never hear of it until a person resumes the work. */
    @Test
    void aBlockedUnappliedJournalIsADiscrepancyAndNeverPasses() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        kernel.walletLink.inject(Mode.CONFLICT, "/capture");
        UUID operation =
                pending(kernel.win(CASINO, reservation, "250.00", key())).id("operationId");
        Kernel.await(
                () -> kernel.operation(CASINO, operation),
                r -> r.body().get("recoveryBlocked").asBoolean());
        kernel.walletLink.heal();

        Response result = run();

        assertThat(result.text("status")).as(result.body().toString()).isEqualTo("DISCREPANCIES");
        assertThat(findings(wallet)).contains("BLOCKED_UNAPPLIED_JOURNAL");
    }

    @Test
    void anUnappliedJournalFreezesTheWalletButExistingObligationsStillSettle() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID healthy = kernel.fundedWallet("10.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        // A journal that no operation will ever apply.
        List<Map<String, String>> lines = List.of(
                Map.of("account", "SYNTHETIC_FUNDING_CLEARING", "accountRef", "", "side", "D", "amount", "5.00"),
                Map.of(
                        "account",
                        "PLAYER_CASH_LIABILITY",
                        "accountRef",
                        wallet.toString(),
                        "side",
                        "C",
                        "amount",
                        "5.00"));
        assertThat(kernel.post(
                                Kernel.url(kernel.ledger),
                                TRANSACTIONS,
                                "/internal/v1/journals",
                                kernel.body(
                                        "intentHash",
                                        Kernel.SYNTHETIC_INTENT,
                                        "postingKey",
                                        "rogue-" + wallet,
                                        "operationId",
                                        UUID.randomUUID(),
                                        "currency",
                                        "XTS",
                                        "lines",
                                        lines))
                        .status())
                .isEqualTo(200);

        Response result = run();

        assertThat(result.text("status")).isEqualTo("DISCREPANCIES");
        assertThat(number(result, "discrepant")).isOne();
        assertThat(number(result, "consistent")).isOne();
        assertThat(findings(wallet)).containsExactlyInAnyOrder("JOURNAL_WITHOUT_MOVEMENT", "BALANCE_MISMATCH");
        assertThat(findings(healthy)).isEmpty();
        // Evidence only: reconciliation corrected nothing.
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("900.00", "100.00"));
        Response refused = kernel.reserve(CASINO, wallet, "CASINO", "1.00", key());
        assertThat(refused.text("status")).isEqualTo("REJECTED");
        assertThat(refused.text("reason")).isEqualTo("WALLET_BLOCKED");
        succeeded(kernel.win(CASINO, reservation, "250.00", key()));
        succeeded(kernel.reserve(CASINO, healthy, "CASINO", "1.00", key()));
    }

    @Test
    void aMovementThatCitesAMissingJournalIsDetected() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        Map<String, Object> credit = kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "commandKey",
                "rogue-" + wallet,
                "operationId",
                UUID.randomUUID(),
                "journalId",
                UUID.randomUUID(),
                "amount",
                "5.00",
                "currency",
                "XTS");
        assertThat(kernel.post(
                                Kernel.url(kernel.wallet),
                                TRANSACTIONS,
                                "/internal/v1/wallets/" + wallet + "/credits",
                                credit)
                        .status())
                .isEqualTo(200);

        assertThat(run().text("status")).isEqualTo("DISCREPANCIES");

        assertThat(findings(wallet)).containsExactlyInAnyOrder("MOVEMENT_WITHOUT_JOURNAL", "BALANCE_MISMATCH");
    }

    @Test
    void aMissingSourceFailsTheRunAndFreezesNothing() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");

        Response result = run();

        assertThat(result.text("status")).isEqualTo("FAILED");
        assertThat(number(result, "consistent")).isZero();
        assertThat(findings(wallet)).isEmpty();
        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()));
    }

    @Test
    void onlyTheGrantedCredentialRunsOrReadsAndOnlyWithinItsScopes() {
        var url = Kernel.url(reconciliation);
        Map<String, Object> foreign = kernel.body();
        foreign.put("tenantId", UUID.randomUUID());

        assertThat(kernel.post(url, OPERATIONS, "/v1/reconciliation/runs", foreign)
                        .status())
                .isEqualTo(403);
        assertThat(kernel.post(url, CASINO, "/v1/reconciliation/runs", kernel.body())
                        .status())
                .isEqualTo(401);
        // No reconciliation credential moves money, reading cannot freeze, and none is accepted
        // by a service it was not issued for.
        UUID wallet = kernel.fundedWallet("100.00");
        Map<String, Object> hold = kernel.body(
                "intentHash",
                Kernel.SYNTHETIC_INTENT,
                "commandKey",
                "x-" + wallet,
                "operationId",
                UUID.randomUUID(),
                "holdId",
                UUID.randomUUID(),
                "amount",
                "1.00",
                "currency",
                "XTS");
        Map<String, Object> freeze = kernel.body("reason", "synthetic");
        var walletUrl = Kernel.url(kernel.wallet);
        String base = "/internal/v1/wallets/" + wallet;
        for (String token : List.of(Kernel.RECONCILIATION_WALLET, Kernel.RECONCILIATION_FREEZE)) {
            assertThat(kernel.post(walletUrl, token, base + "/holds", hold).status())
                    .isEqualTo(403);
        }
        assertThat(kernel.post(walletUrl, Kernel.RECONCILIATION_WALLET, base + "/freeze", freeze)
                        .status())
                .isEqualTo(403);
        for (String token : List.of(Kernel.RECONCILIATION_LEDGER, Kernel.RECONCILIATION_TRANSACTIONS)) {
            assertThat(kernel.post(walletUrl, token, base + "/freeze", freeze).status())
                    .isEqualTo(401);
        }
        assertThat(kernel.post(
                                Kernel.url(kernel.ledger),
                                Kernel.RECONCILIATION_LEDGER,
                                "/internal/v1/journals",
                                kernel.body("postingKey", "x", "operationId", UUID.randomUUID(), "currency", "XTS"))
                        .status())
                .isEqualTo(403);
        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()));
    }

    /** A client that predates pagination sends no limit and must still read the whole history. */
    @Test
    void historyReadsAreCompleteWithoutALimitAndPagedWithOne() {
        UUID wallet = kernel.fundedWallet("100.00");
        succeeded(kernel.deposit(wallet, "1.00", key()));
        succeeded(kernel.deposit(wallet, "1.00", key()));
        String query = kernel.scopeQuery();
        record History(java.net.URI base, String token, String path, String field) {}
        for (History history : List.of(
                new History(
                        Kernel.url(kernel.wallet),
                        Kernel.RECONCILIATION_WALLET,
                        "/internal/v1/wallets/" + wallet + "/audit" + query,
                        "movements"),
                new History(
                        Kernel.url(kernel.ledger),
                        Kernel.RECONCILIATION_LEDGER,
                        "/internal/v1/positions/player-cash/" + wallet + "/journals" + query + "&currency=XTS",
                        "journals"))) {
            Response complete = kernel.get(history.base(), history.token(), history.path());
            assertThat(complete.body().get(history.field()).size()).isEqualTo(3);
            assertThat(complete.text("nextAfter")).isNull();

            Response first = kernel.get(history.base(), history.token(), history.path() + "&limit=2");
            assertThat(first.body().get(history.field()).size()).isEqualTo(2);
            Response rest = kernel.get(
                    history.base(), history.token(), history.path() + "&limit=2&after=" + first.text("nextAfter"));
            assertThat(rest.body().get(history.field()).size()).isOne();
            assertThat(rest.text("nextAfter")).isNull();
        }
    }

    @Test
    void playerCashLinesThatNoWalletExplainsAreEvidence() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        List<UUID> unknown = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        // More orphans than one test page holds, so that the reference listing paginates.
        for (UUID reference : unknown) {
            postRogueJournal(reference);
        }

        Response result = run();

        assertThat(result.text("status")).as(result.body().toString()).isEqualTo("DISCREPANCIES");
        assertThat(number(result, "orphanAccounts")).isEqualTo(3);
        assertThat(number(result, "discrepant")).isZero();
        assertThat(number(result, "consistent")).isOne();
        Response evidence = kernel.get(
                Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation/discrepancies" + kernel.scopeQuery());
        List<String> references = new ArrayList<>();
        for (JsonNode node : evidence.body().get("discrepancies")) {
            assertThat(node.get("kind").asString()).isEqualTo("ORPHAN_LEDGER_ACCOUNT");
            assertThat(node.get("walletId").isNull()).isTrue();
            assertThat(node.get("walletFrozen").asBoolean()).isFalse();
            references.add(node.get("accountRef").asString());
        }
        assertThat(references)
                .containsExactlyInAnyOrderElementsOf(
                        unknown.stream().map(UUID::toString).toList());
        // An orphan blames no existing wallet.
        succeeded(kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()));
    }

    private static Response read(String path) {
        return kernel.get(Kernel.url(reconciliation), OPERATIONS, "/v1/reconciliation" + path);
    }

    /** The findings of one wallet in one run, with whether each says the wallet was frozen. */
    private static List<String> evidence(UUID runId, UUID wallet) {
        List<String> rows = new ArrayList<>();
        for (JsonNode node : read("/discrepancies" + kernel.scopeQuery()).body().get("discrepancies")) {
            if (runId.toString().equals(node.get("runId").asString())
                    && wallet.toString().equals(node.get("walletId").asString())) {
                rows.add(node.get("kind").asString() + ":"
                        + node.get("walletFrozen").asBoolean());
            }
        }
        return rows;
    }

    private static long stored(String sql, Object... parameters) {
        return kernel.count("reconciliation", sql, parameters);
    }

    private static String reserveStatus(UUID wallet) {
        return kernel.reserve(CASINO, wallet, "CASINO", "1.00", key()).text("status");
    }

    @Test
    void aFailedFreezeKeepsTheEvidenceAndFailsTheRun() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        postRogueJournal(wallet);
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/freeze");

        Response failed = run();

        assertThat(failed.text("status")).as(failed.body().toString()).isEqualTo("FAILED");
        assertThat(number(failed, "discrepant")).isZero();
        assertThat(evidence(failed.id("runId"), wallet))
                .containsExactlyInAnyOrder("JOURNAL_WITHOUT_MOVEMENT:false", "BALANCE_MISMATCH:false");
        assertThat(reserveStatus(wallet)).isEqualTo("SUCCEEDED");

        kernel.walletLink.heal();
        Response found = run();
        assertThat(found.text("status")).as(found.body().toString()).isEqualTo("DISCREPANCIES");
        assertThat(reserveStatus(wallet)).isEqualTo("REJECTED");
    }

    @Test
    void aSecondRunOverAFrozenWalletStillSucceedsAndKeepsTheFirstReason() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        postRogueJournal(wallet);
        UUID first = run().id("runId");

        Response second = run();

        assertThat(second.text("status")).as(second.body().toString()).isEqualTo("DISCREPANCIES");
        assertThat(evidence(second.id("runId"), wallet))
                .containsExactlyInAnyOrder("JOURNAL_WITHOUT_MOVEMENT:true", "BALANCE_MISMATCH:true");
        assertThat(kernel.count(
                        "wallet",
                        "SELECT count(*) FROM wallet_account WHERE id = ? AND frozen_reason = ?",
                        wallet,
                        "Reconciliation run " + first))
                .isOne();
    }

    @Test
    void runsAreReadableOnlyInTheirScope() {
        Response created = run();
        String path = "/runs/" + created.id("runId");

        Response same = read(path + kernel.scopeQuery());
        assertThat(same.status()).isEqualTo(200);
        assertThat(same.body()).isEqualTo(created.body());
        assertCode(read(path + "?tenantId=" + kernel.otherTenant + "&bookId=" + kernel.otherBook), 404, "NOT_FOUND");
        assertCode(read(path + "?tenantId=" + UUID.randomUUID() + "&bookId=" + kernel.book), 403, "FORBIDDEN");
        assertCode(read("/runs/" + UUID.randomUUID() + kernel.scopeQuery()), 404, "NOT_FOUND");
        assertCode(
                kernel.post(
                        Kernel.url(reconciliation),
                        OPERATIONS,
                        "/v1/reconciliation/runs",
                        Map.of("bookId", kernel.book)),
                400,
                "SCOPE_REQUIRED");
    }

    @Test
    void theDiscrepancyListingChecksItsLimitBeforeTheScope() throws IOException {
        freshScope();
        postRogueJournal(UUID.randomUUID());
        postRogueJournal(UUID.randomUUID());
        run();
        String foreign = "?tenantId=" + UUID.randomUUID() + "&bookId=" + kernel.book;

        for (String limit : List.of("&limit=0", "&limit=501")) {
            assertCode(read("/discrepancies" + kernel.scopeQuery() + limit), 400, "INVALID_REQUEST");
        }
        assertCode(read("/discrepancies" + foreign + "&limit=0"), 400, "INVALID_REQUEST");
        assertCode(read("/discrepancies" + foreign), 403, "FORBIDDEN");
        assertThat(read("/discrepancies" + kernel.scopeQuery() + "&limit=1")
                        .body()
                        .get("discrepancies")
                        .size())
                .isOne();
    }

    private static void assertCode(Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.text("code")).isEqualTo(code);
    }

    private static final String RUN_FACT = "SELECT count(*) FROM outbox_event WHERE aggregate_id = ?"
            + " AND event_type = ? AND aggregate_type = 'ReconciliationRun' AND aggregate_version = 1"
            + " AND payload = jsonb_build_object('status', ?::text, 'discrepantWallets', ?::int,"
            + " 'orphanAccounts', ?::int)";

    @Test
    void aRunPersistsItsTotalsEvidenceAndFacts() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.fundedWallet("5.00");
        postRogueJournal(wallet);
        UUID orphan = UUID.randomUUID();
        postRogueJournal(orphan);

        UUID runId = run().id("runId");

        assertThat(stored(
                        "SELECT count(*) FROM reconciliation_run WHERE id = ? AND status = 'DISCREPANCIES'"
                                + " AND consistent = 1 AND in_flight = 0 AND inconclusive = 0 AND discrepant = 1"
                                + " AND orphans = 1 AND finished_at IS NOT NULL AND requested_by = 'operations'",
                        runId))
                .isOne();
        assertThat(stored(
                        "SELECT count(*) FROM discrepancy WHERE run_id = ? AND wallet_id = ? AND wallet_frozen"
                                + " AND ((kind = 'JOURNAL_WITHOUT_MOVEMENT' AND journal_id IS NOT NULL)"
                                + " OR (kind = 'BALANCE_MISMATCH' AND journal_id IS NULL))"
                                + " AND account_ref IS NULL AND currency IS NULL",
                        runId,
                        wallet))
                .isEqualTo(2);
        assertThat(stored(
                        "SELECT count(*) FROM discrepancy WHERE run_id = ? AND wallet_id IS NULL"
                                + " AND kind = 'ORPHAN_LEDGER_ACCOUNT' AND account_ref = ? AND currency = 'XTS'"
                                + " AND detail = 'Player cash lines that match no wallet of the scope'"
                                + " AND NOT wallet_frozen",
                        runId,
                        orphan.toString()))
                .isOne();
        assertThat(stored(RUN_FACT, runId, "ReconciliationFailed", "DISCREPANCIES", 1, 1))
                .isOne();
        // One fact per finding, with the wallet only where one exists, correlated with the run.
        assertThat(stored(
                        "SELECT count(*) FROM discrepancy d JOIN outbox_event e ON e.aggregate_id = d.id"
                                + " JOIN outbox_event r ON r.aggregate_id = d.run_id"
                                + " WHERE d.run_id = ? AND e.event_type = 'DiscrepancyOpened'"
                                + " AND e.aggregate_type = 'Discrepancy' AND e.aggregate_version = 1"
                                + " AND e.payload = jsonb_strip_nulls("
                                + "jsonb_build_object('walletId', d.wallet_id, 'kind', d.kind))"
                                + " AND e.correlation_id = r.correlation_id",
                        runId))
                .isEqualTo(3);

        MeterRegistry meters = reconciliation.getBean(MeterRegistry.class);
        assertThat(meters.get("ebenyra.reconciliation.runs")
                        .tag("status", "DISCREPANCIES")
                        .counter()
                        .count())
                .isPositive();
        assertThat(meters.get("ebenyra.reconciliation.discrepancies")
                        .tag("kind", "ORPHAN_LEDGER_ACCOUNT")
                        .counter()
                        .count())
                .isPositive();
        assertThat((long) meters.get("ebenyra.reconciliation.discrepant.wallets")
                        .gauge()
                        .value())
                .isEqualTo(stored("SELECT count(DISTINCT coalesce(wallet_id::text, account_ref)) FROM discrepancy"));
    }

    @Test
    void anUnreadableSourceAndWorkInFlightPublishAnInconclusiveFact() throws IOException {
        freshScope();
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "10.00");
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/capture");
        pending(kernel.win(CASINO, reservation, "25.00", key()));
        UUID inFlight = run().id("runId");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        UUID failed = run().id("runId");

        assertThat(stored(RUN_FACT, inFlight, "ReconciliationInconclusive", "INCONCLUSIVE", 0, 0))
                .isOne();
        assertThat(stored(RUN_FACT, failed, "ReconciliationInconclusive", "FAILED", 0, 0))
                .isOne();
    }

    private static void postRogueJournal(UUID reference) {
        List<Map<String, String>> lines = List.of(
                Map.of("account", "SYNTHETIC_FUNDING_CLEARING", "accountRef", "", "side", "D", "amount", "5.00"),
                Map.of(
                        "account",
                        "PLAYER_CASH_LIABILITY",
                        "accountRef",
                        reference.toString(),
                        "side",
                        "C",
                        "amount",
                        "5.00"));
        Response response = kernel.post(
                Kernel.url(kernel.ledger),
                TRANSACTIONS,
                "/internal/v1/journals",
                kernel.body(
                        "intentHash",
                        Kernel.SYNTHETIC_INTENT,
                        "postingKey",
                        "rogue-" + reference,
                        "operationId",
                        UUID.randomUUID(),
                        "currency",
                        "XTS",
                        "lines",
                        lines));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
    }
}
