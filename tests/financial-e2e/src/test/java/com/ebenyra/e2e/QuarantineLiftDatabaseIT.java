package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What the database of Transactions proves again when a lift is inserted (ADR-021), whatever the application says:
 * the operation that the quarantine names succeeded with exactly the recorded intent, in the scope of the lift, and a
 * reservation is terminal and decided by that operation; the mode LIFT is admitted only in the reconciliation phase
 * while the gate is not open and only for the table of lifts; the record is append only.
 *
 * <p>Every test runs inside one transaction of the owner role that is rolled back, so that the gate of the running
 * services is never changed for anyone else. The services are running only so that the database holds real
 * operations: a deposit and a winning reservation that settled.
 */
class QuarantineLiftDatabaseIT {

    private static Kernel kernel;
    private static String depositId;
    private static String depositIntent;
    private static String depositScope;
    private static String reservationId;
    private static String decisionId;
    private static String decisionIntent;
    private static String decisionScope;

    @BeforeAll
    static void startServices() throws Exception {
        kernel = new Kernel();
        UUID wallet = kernel.fundedWallet("100.00");
        Kernel.succeeded(kernel.win(Kernel.CASINO, kernel.reserved(wallet, "10.00"), "20.00", Kernel.key()));
        List<String> deposit = Databases.rows(
                "transactions",
                "SELECT concat_ws(' ', id, payload_hash, tenant_id || '.' || book_id) FROM money_operation"
                        + " WHERE type = 'DEPOSIT' AND status = 'SUCCEEDED' ORDER BY created_at LIMIT 1");
        String[] parts = deposit.getFirst().split(" ");
        depositId = parts[0];
        depositIntent = parts[1];
        depositScope = parts[2];
        String[] decision = Databases.rows(
                        "transactions",
                        "SELECT concat_ws(' ', id, payload_hash, tenant_id || '.' || book_id, reservation_id)"
                                + " FROM money_operation WHERE type = 'FINALIZE_WIN' AND status = 'SUCCEEDED' LIMIT 1")
                .getFirst()
                .split(" ");
        decisionId = decision[0];
        decisionIntent = decision[1];
        decisionScope = decision[2];
        reservationId = decision[3];
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    private static final String DIGEST = "e".repeat(64);

    private static String quarantine(String finding, String category, String subject, String expected, String intent) {
        return "INSERT INTO recovery_quarantine (finding_id, incident_id, epoch, category, subject,"
                + " expected_operation_id, intent_hash) VALUES ('" + finding + "', gen_random_uuid(),"
                + " (SELECT epoch FROM recovery_gate), '" + category + "', '" + subject + "', '" + expected + "', '"
                + intent + "')";
    }

    private static String lift(String finding, String scope) {
        return "INSERT INTO quarantine_lift (finding_id, lift_incident_id, lift_epoch, disposition, scope,"
                + " lift_request_digest, authorization_digest, approvals_digest, technical_digest, financial_digest,"
                + " basis_run_digest, basis_run_sequence, trust_version) VALUES ('" + finding + "', gen_random_uuid(),"
                + " (SELECT epoch FROM recovery_gate), 'ORIGINAL_INTENT_RESOLVED', '" + scope + "', '" + DIGEST
                + "', '" + DIGEST + "', '" + DIGEST + "', '" + DIGEST + "', '" + DIGEST + "', '" + DIGEST + "', 2, 1)";
    }

    private static void admit(Statement statement, String mode, String leasePhase) throws SQLException {
        statement.execute("SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text || ':" + mode
                + ":" + leasePhase + "', true)");
    }

    /**
     * Runs the work in one transaction that is always rolled back, with the gate row of the service moved to the phase
     * in the first place. The steps say which admission each statement runs under.
     */
    private static void inTransaction(String gatePhase, Work work) throws SQLException {
        try (Connection connection = Kernel.connect("transactions", "transactions_owner")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                if (!gatePhase.equals("OPEN")) {
                    statement.execute("UPDATE recovery_gate SET phase = '" + gatePhase + "'");
                }
                work.run(statement);
            } finally {
                connection.rollback();
            }
        }
    }

    private interface Work {
        void run(Statement statement) throws SQLException;
    }

    private static void quarantineThenLift(
            Statement statement, String category, String subject, String expected, String intent, String scope)
            throws SQLException {
        admit(statement, "QUARANTINE", "RECONCILING");
        statement.execute(quarantine("f-1", category, subject, expected, intent));
        admit(statement, "LIFT", "RECONCILING");
        statement.execute(lift("f-1", scope));
    }

    private static void assertRefusedBy(String message, String gatePhase, Work work) {
        assertThatThrownBy(() -> inTransaction(gatePhase, work))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(message);
    }

    @Test
    void anOperationThatSucceededByTheRecordedIntentInTheScopeIsLiftedUnderTheLiftModeOnly() throws SQLException {
        inTransaction("REASSERTING", statement -> {
            quarantineThenLift(statement, "OPERATION", depositId, depositId, depositIntent, depositScope);
            try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM quarantine_lift")) {
                rows.next();
                assertThat(rows.getLong(1)).isOne();
            }
        });
        // A reservation is lifted by the decision about it, once the reservation is terminal.
        inTransaction("FENCED", statement -> {
            quarantineThenLift(statement, "RESERVATION", reservationId, decisionId, decisionIntent, decisionScope);
        });
    }

    @Test
    void aLiftOfWhatDidNotCompleteByItsRecordedIntentIsRefusedByTheDatabase() throws SQLException {
        // Another intent than the one that the operation completed by.
        assertRefusedBy(
                "did not complete by the recorded intent",
                "REASSERTING",
                statement ->
                        quarantineThenLift(statement, "OPERATION", depositId, depositId, "a".repeat(64), depositScope));
        // Another scope than the operation's.
        assertRefusedBy(
                "not in the scope of the lift",
                "REASSERTING",
                statement -> quarantineThenLift(
                        statement,
                        "OPERATION",
                        depositId,
                        depositId,
                        depositIntent,
                        UUID.randomUUID() + "." + UUID.randomUUID()));
        // An operation that does not exist.
        UUID missing = UUID.randomUUID();
        assertRefusedBy(
                "does not exist",
                "REASSERTING",
                statement -> quarantineThenLift(
                        statement, "OPERATION", missing.toString(), missing.toString(), depositIntent, depositScope));
        // A legacy record has no intent to verify.
        assertRefusedBy(
                "legacy",
                "REASSERTING",
                statement ->
                        quarantineThenLift(statement, "LEGACY", depositId, depositId, depositIntent, depositScope));
        // The quarantined operation is the subject itself for an operation.
        assertRefusedBy(
                "not the one that succeeded",
                "REASSERTING",
                statement -> quarantineThenLift(
                        statement, "OPERATION", UUID.randomUUID().toString(), depositId, depositIntent, depositScope));
        // A lift of nothing that is quarantined.
        assertRefusedBy("is not quarantined here", "REASSERTING", statement -> {
            admit(statement, "LIFT", "RECONCILING");
            statement.execute(lift("never-quarantined", depositScope));
        });
    }

    @Test
    void aReservationQuarantineNeedsTheDecisionAboutItAndATerminalReservation() throws SQLException {
        // The deposit is not a decision about the reservation.
        assertRefusedBy(
                "not the decision about the quarantined reservation",
                "REASSERTING",
                statement -> quarantineThenLift(
                        statement, "RESERVATION", reservationId, depositId, depositIntent, depositScope));
        // A reservation that was not decided by the operation that is named.
        assertRefusedBy(
                "not the decision about the quarantined reservation",
                "REASSERTING",
                statement -> quarantineThenLift(
                        statement,
                        "RESERVATION",
                        UUID.randomUUID().toString(),
                        decisionId,
                        decisionIntent,
                        decisionScope));
    }

    @Test
    void anOperationThatIsPendingOrRejectedIsNotResolved() throws SQLException {
        for (String status : List.of("PENDING", "REJECTED")) {
            UUID pending = UUID.randomUUID();
            assertRefusedBy("has not succeeded", "OPEN", statement -> {
                admit(statement, "REGULAR", "OPEN");
                statement.execute("INSERT INTO money_operation (id, tenant_id, book_id, caller, type,"
                        + " idempotency_key, payload_hash, wallet_id, currency, amount_minor, step, status,"
                        + " next_attempt_at, lease_expires_at, identity_version) VALUES ('" + pending
                        + "', gen_random_uuid(), gen_random_uuid(), 'x', 'DEPOSIT', '" + pending + "',"
                        + " repeat('0', 64), gen_random_uuid(), 'XTS', 1, 'WALLET_VERIFY', 'PENDING',"
                        + " now() + interval '1 day', now() + interval '1 day', 1)");
                if (status.equals("REJECTED")) {
                    statement.execute("UPDATE money_operation SET status = 'REJECTED' WHERE id = '" + pending + "'");
                }
                statement.execute("UPDATE recovery_gate SET phase = 'REASSERTING'");
                admit(statement, "QUARANTINE", "RECONCILING");
                statement.execute(
                        quarantine("f-1", "OPERATION", pending.toString(), pending.toString(), "0".repeat(64)));
                admit(statement, "LIFT", "RECONCILING");
                String scope;
                try (ResultSet row = statement.executeQuery(
                        "SELECT tenant_id || '.' || book_id FROM money_operation WHERE id = '" + pending + "'")) {
                    row.next();
                    scope = row.getString(1);
                }
                statement.execute(lift("f-1", scope));
            });
        }
    }

    @Test
    void theLiftModeIsAdmittedOnlyInTheReconciliationPhaseWhileTheGateIsNotOpen() throws SQLException {
        // The gate is open: no lift, whatever the lease says.
        assertRefusedBy(
                "a lift needs the lease phase RECONCILING and a gate that is not open",
                "OPEN",
                statement ->
                        quarantineThenLift(statement, "OPERATION", depositId, depositId, depositIntent, depositScope));
        // The gate is not open and the lease is in another phase.
        for (String phase : List.of("REASSERTING", "OPEN", "FENCED")) {
            assertRefusedBy("a lift needs the lease phase RECONCILING", "REASSERTING", statement -> {
                admit(statement, "QUARANTINE", "RECONCILING");
                statement.execute(quarantine("f-1", "OPERATION", depositId, depositId, depositIntent));
                admit(statement, "LIFT", phase);
                statement.execute(lift("f-1", depositScope));
            });
        }
        // No admission at all, and another epoch.
        assertRefusedBy("RECOVERY_NOT_ADMITTED", "REASSERTING", statement -> {
            admit(statement, "QUARANTINE", "RECONCILING");
            statement.execute(quarantine("f-1", "OPERATION", depositId, depositId, depositIntent));
            statement.execute("SELECT set_config('ebenyra.admission', '', true)");
            statement.execute(lift("f-1", depositScope));
        });
        assertRefusedBy("admitted in epoch 999999", "REASSERTING", statement -> {
            admit(statement, "QUARANTINE", "RECONCILING");
            statement.execute(quarantine("f-1", "OPERATION", depositId, depositId, depositIntent));
            statement.execute("SELECT set_config('ebenyra.admission', '999999:LIFT:RECONCILING', true)");
            statement.execute(lift("f-1", depositScope));
        });
    }

    @Test
    void noTableThatHoldsMoneyNorAnyRecoveryTableButTheLiftsAdmitsTheLiftMode() throws SQLException {
        // The catalog: only quarantine_lift lists the mode among the modes of its admission trigger.
        assertThat(Databases.rows(
                        "transactions",
                        "SELECT DISTINCT c.relname FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid"
                                + " JOIN pg_proc p ON p.oid = t.tgfoid WHERE p.proname = 'recovery_assert_admitted'"
                                + " AND encode(t.tgargs, 'escape') LIKE '%LIFT%' ORDER BY 1"))
                .containsExactly("quarantine_lift");
        // And by trying: the mode is refused for every other table that recovery writes.
        assertRefusedBy("mode LIFT may not change recovery_quarantine", "REASSERTING", statement -> {
            admit(statement, "LIFT", "RECONCILING");
            statement.execute(quarantine("f-2", "OPERATION", depositId, depositId, depositIntent));
        });
        assertRefusedBy("mode LIFT may not change restore_step", "REASSERTING", statement -> {
            admit(statement, "LIFT", "RECONCILING");
            statement.execute("INSERT INTO restore_step (incident_id, epoch, pass, owner, operation_id, step, outcome)"
                    + " VALUES (gen_random_uuid(), 1, 1, 'wallet', gen_random_uuid(), 'WALLET_HOLD', 'APPLIED')");
        });
        assertRefusedBy("mode LIFT may not change money_operation", "REASSERTING", statement -> {
            admit(statement, "LIFT", "RECONCILING");
            statement.execute("INSERT INTO money_operation (id, tenant_id, book_id, caller, type, idempotency_key,"
                    + " payload_hash, wallet_id, currency, amount_minor, step, status, next_attempt_at,"
                    + " lease_expires_at, identity_version) VALUES (gen_random_uuid(), gen_random_uuid(),"
                    + " gen_random_uuid(), 'x', 'DEPOSIT', gen_random_uuid()::text, repeat('0', 64),"
                    + " gen_random_uuid(), 'XTS', 1, 'WALLET_VERIFY', 'PENDING', now(), now(), 1)");
        });
        assertRefusedBy("mode LIFT may not change reservation", "REASSERTING", statement -> {
            admit(statement, "LIFT", "RECONCILING");
            statement.execute("INSERT INTO reservation (reservation_id, tenant_id, book_id, caller, wallet_id, product,"
                    + " currency, amount_minor, state) VALUES (gen_random_uuid(), gen_random_uuid(),"
                    + " gen_random_uuid(), 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVE_PENDING')");
        });
    }

    @Test
    void aLiftIsAppendOnlyAndIsNeverTruncatedOrChanged() throws SQLException {
        for (String sql : List.of(
                "UPDATE quarantine_lift SET trust_version = 2",
                "DELETE FROM quarantine_lift",
                "TRUNCATE quarantine_lift")) {
            assertRefusedBy("append-only", "REASSERTING", statement -> {
                quarantineThenLift(statement, "OPERATION", depositId, depositId, depositIntent, depositScope);
                admit(statement, "LIFT", "RECONCILING");
                statement.execute(sql);
            });
        }
        // The quarantine that was lifted stays, too.
        assertRefusedBy("append-only", "REASSERTING", statement -> {
            quarantineThenLift(statement, "OPERATION", depositId, depositId, depositIntent, depositScope);
            admit(statement, "QUARANTINE", "RECONCILING");
            statement.execute("DELETE FROM recovery_quarantine");
        });
        // A disposition other than the one that exists is refused by the table itself.
        assertRefusedBy("quarantine_lift_disposition_check", "REASSERTING", statement -> {
            admit(statement, "QUARANTINE", "RECONCILING");
            statement.execute(quarantine("f-1", "OPERATION", depositId, depositId, depositIntent));
            admit(statement, "LIFT", "RECONCILING");
            statement.execute(lift("f-1", depositScope).replace("ORIGINAL_INTENT_RESOLVED", "OPERATION_VOIDED"));
        });
    }

    @Test
    void theProofIsMadeWithTheRightsOfTheCallerAndNeverWithThoseOfTheOwnerOfTheFunction() throws SQLException {
        assertThat(Databases.rows(
                        "transactions", "SELECT prosecdef::text FROM pg_proc WHERE proname = 'guard_quarantine_lift'"))
                .containsExactly("false");
        assertThat(
                        Databases.rows(
                                "transactions",
                                "SELECT proname FROM pg_proc WHERE prosecdef AND pronamespace = to_regnamespace(current_schema())"))
                .isEmpty();
        // The function resolves names in the schema of the service first and never in a temporary schema.
        assertThat(Databases.rows(
                        "transactions",
                        "SELECT array_to_string(proconfig, ',') FROM pg_proc WHERE proname = 'guard_quarantine_lift'"))
                .singleElement()
                .asString()
                .contains("search_path")
                .contains("pg_temp");
    }

    @Test
    void theRuntimeRoleReadsAndInsertsLiftsAndNothingMore() throws SQLException {
        try (Connection connection = Kernel.connect("transactions", "transactions_app");
                Statement statement = connection.createStatement()) {
            statement.execute("SELECT count(*) FROM quarantine_lift");
            for (String sql : List.of("UPDATE quarantine_lift SET trust_version = 2", "DELETE FROM quarantine_lift")) {
                assertThatThrownBy(() -> statement.execute(sql))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("permission denied");
            }
        }
    }
}
