package com.ebenyra.reconciliation.adapter.out.persistence;

import com.ebenyra.platform.core.Scope;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.domain.Discrepancy;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.Orphan;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** All SQL of the Reconciliation database. */
@Repository
public class JdbcReconciliationRuns implements ReconciliationRuns {

    private final JdbcClient jdbc;

    public JdbcReconciliationRuns(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void start(UUID runId, Scope scope, String requestedBy) {
        jdbc.sql("""
                        INSERT INTO reconciliation_run (id, tenant_id, book_id, requested_by, status)
                        VALUES (:id, :tenant, :book, :by, 'RUNNING')""")
                .param("id", runId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("by", requestedBy)
                .update();
    }

    @Override
    public void finish(UUID runId, RunStatus status, RunTotals totals) {
        jdbc.sql("""
                        UPDATE reconciliation_run SET status = :status, consistent = :consistent,
                            in_flight = :inFlight, inconclusive = :inconclusive,
                            discrepant = :discrepant, orphans = :orphans, finished_at = now()
                        WHERE id = :id AND status = 'RUNNING'""")
                .param("status", status.name())
                .param("consistent", totals.consistent())
                .param("inFlight", totals.inFlight())
                .param("inconclusive", totals.inconclusive())
                .param("discrepant", totals.discrepant())
                .param("orphans", totals.orphans())
                .param("id", runId)
                .update();
    }

    @Override
    public UUID recordFinding(UUID runId, Scope scope, UUID walletId, Evaluator.Finding finding) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO discrepancy (id, run_id, tenant_id, book_id, wallet_id, kind,
                            journal_id, detail)
                        VALUES (:id, :run, :tenant, :book, :wallet, :kind, CAST(:journal AS uuid),
                            :detail)""")
                .param("id", id)
                .param("run", runId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", walletId)
                .param("kind", finding.kind().name())
                .param("journal", finding.journalId())
                .param("detail", finding.detail())
                .update();
        return id;
    }

    @Override
    public UUID recordOrphan(UUID runId, Scope scope, Orphan orphan) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO discrepancy (id, run_id, tenant_id, book_id, wallet_id, kind,
                            account_ref, currency, detail)
                        VALUES (:id, :run, :tenant, :book, CAST(:wallet AS uuid),
                            'ORPHAN_LEDGER_ACCOUNT', :ref, :currency, :detail)""")
                .param("id", id)
                .param("run", runId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("wallet", orphan.walletId())
                .param("ref", orphan.accountRef())
                .param("currency", orphan.currency())
                .param("detail", orphan.detail())
                .update();
        return id;
    }

    @Override
    public void markFrozen(UUID runId, UUID walletId) {
        jdbc.sql("UPDATE discrepancy SET wallet_frozen = true WHERE run_id = :run AND wallet_id = :wallet")
                .param("run", runId)
                .param("wallet", walletId)
                .update();
    }

    @Override
    public Optional<ReconciliationRun> find(Scope scope, UUID runId) {
        return jdbc.sql("""
                        SELECT * FROM reconciliation_run
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book""")
                .param("id", runId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query(JdbcReconciliationRuns::run)
                .optional();
    }

    @Override
    public List<Discrepancy> discrepancies(Scope scope, int limit) {
        return jdbc.sql("""
                        SELECT * FROM discrepancy WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY detected_at DESC, id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("limit", limit)
                .query((row, n) -> new Discrepancy(
                        row.getObject("id", UUID.class),
                        row.getObject("run_id", UUID.class),
                        row.getObject("wallet_id", UUID.class),
                        Evaluator.Kind.valueOf(row.getString("kind")),
                        row.getObject("journal_id", UUID.class),
                        row.getString("detail"),
                        row.getBoolean("wallet_frozen"),
                        row.getTimestamp("detected_at").toInstant(),
                        row.getString("account_ref"),
                        row.getString("currency")))
                .list();
    }

    @Override
    public long discrepantWallets() {
        return jdbc.sql("SELECT count(DISTINCT coalesce(wallet_id::text, account_ref)) FROM discrepancy")
                .query(Long.class)
                .single();
    }

    private static ReconciliationRun run(ResultSet row, int rowNumber) throws SQLException {
        Timestamp finished = row.getTimestamp("finished_at");
        RunTotals totals = new RunTotals(
                row.getInt("consistent"),
                row.getInt("in_flight"),
                row.getInt("inconclusive"),
                row.getInt("discrepant"),
                row.getInt("orphans"));
        return new ReconciliationRun(
                row.getObject("id", UUID.class),
                RunStatus.valueOf(row.getString("status")),
                totals.walletsChecked(),
                totals.consistent(),
                totals.inFlight(),
                totals.inconclusive(),
                totals.discrepant(),
                totals.orphans(),
                row.getTimestamp("started_at").toInstant(),
                finished == null ? null : finished.toInstant());
    }
}
