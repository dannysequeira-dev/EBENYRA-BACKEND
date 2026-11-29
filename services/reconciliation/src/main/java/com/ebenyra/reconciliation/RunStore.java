package com.ebenyra.reconciliation;

import com.ebenyra.platform.core.Scope;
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
public class RunStore {

    private final JdbcClient jdbc;

    public RunStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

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

    public record Totals(int consistent, int inFlight, int inconclusive, int discrepant, int orphans) {}

    public void finish(UUID runId, RunView.Status status, Totals totals) {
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

    public UUID record(UUID runId, Scope scope, UUID walletId, Evaluator.Finding finding) {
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

    public UUID recordOrphan(
            UUID runId, Scope scope, UUID walletId, String accountRef, String currency, String detail) {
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
                .param("wallet", walletId)
                .param("ref", accountRef)
                .param("currency", currency)
                .param("detail", detail)
                .update();
        return id;
    }

    public void markFrozen(UUID runId, UUID walletId) {
        jdbc.sql("UPDATE discrepancy SET wallet_frozen = true WHERE run_id = :run AND wallet_id = :wallet")
                .param("run", runId)
                .param("wallet", walletId)
                .update();
    }

    public Optional<RunView> find(Scope scope, UUID runId) {
        return jdbc.sql("""
                        SELECT * FROM reconciliation_run
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book""")
                .param("id", runId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query(RunStore::run)
                .optional();
    }

    public List<DiscrepancyView> discrepancies(Scope scope, int limit) {
        return jdbc.sql("""
                        SELECT * FROM discrepancy WHERE tenant_id = :tenant AND book_id = :book
                        ORDER BY detected_at DESC, id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("limit", limit)
                .query((row, n) -> new DiscrepancyView(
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

    /** No resolution workflow exists, so every wallet ever found discrepant is still open. */
    public long discrepantWallets() {
        return jdbc.sql("SELECT count(DISTINCT coalesce(wallet_id::text, account_ref)) FROM discrepancy")
                .query(Long.class)
                .single();
    }

    private static RunView run(ResultSet row, int rowNumber) throws SQLException {
        Timestamp finished = row.getTimestamp("finished_at");
        int consistent = row.getInt("consistent");
        int inFlight = row.getInt("in_flight");
        int inconclusive = row.getInt("inconclusive");
        int discrepant = row.getInt("discrepant");
        int orphans = row.getInt("orphans");
        return new RunView(
                row.getObject("id", UUID.class),
                RunView.Status.valueOf(row.getString("status")),
                consistent + inFlight + inconclusive + discrepant,
                consistent,
                inFlight,
                inconclusive,
                discrepant,
                orphans,
                row.getTimestamp("started_at").toInstant(),
                finished == null ? null : finished.toInstant());
    }
}
