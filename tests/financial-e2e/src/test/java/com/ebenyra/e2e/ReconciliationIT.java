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
    void aBlockedOperationPreventsAPassWithoutFreezing() throws IOException {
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

        assertThat(run().text("status")).isEqualTo("INCONCLUSIVE");
        assertThat(findings(wallet)).isEmpty();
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
