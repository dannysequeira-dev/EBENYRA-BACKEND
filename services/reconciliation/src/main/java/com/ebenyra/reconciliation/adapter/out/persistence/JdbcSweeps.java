package com.ebenyra.reconciliation.adapter.out.persistence;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.Sweeps;
import com.ebenyra.reconciliation.domain.Sweep;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The SQL of scheduled sweeps. Every statement is one statement of its own: nothing here needs a transaction, because
 * a unique index lets one sweep run at a time and the fencing sequence lets only its holder write.
 */
@Repository
public class JdbcSweeps implements Sweeps {

    private final JdbcClient jdbc;

    public JdbcSweeps(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int abandonExpired() {
        return jdbc.sql("""
                        UPDATE reconciliation_sweep SET status = 'ABANDONED', finished_at = now()
                        WHERE status = 'RUNNING' AND lease_expires_at < now()""").update();
    }

    @Override
    public Optional<Sweep> tryStart(String owner, String scopesDigest, int scopeCount, Duration lease) {
        abandonExpired();
        UUID id = UUID.randomUUID();
        try {
            long sequence = jdbc.sql("""
                            INSERT INTO reconciliation_sweep (id, status, owner_instance, scopes_digest, scope_count,
                                lease_expires_at)
                            VALUES (:id, 'RUNNING', :owner, :digest, :count, now() + (:lease * interval '1 millisecond'))
                            RETURNING sequence""")
                    .param("id", id)
                    .param("owner", owner)
                    .param("digest", scopesDigest)
                    .param("count", scopeCount)
                    .param("lease", lease.toMillis())
                    .query(Long.class)
                    .single();
            return Optional.of(new Sweep(id, sequence, owner, scopesDigest, scopeCount));
        } catch (DuplicateKeyException running) {
            return Optional.empty();
        }
    }

    @Override
    public boolean renew(Sweep sweep, Duration lease) {
        return jdbc.sql("""
                                UPDATE reconciliation_sweep SET lease_expires_at = now() + (:lease * interval '1 millisecond')
                                WHERE id = :id AND sequence = :sequence AND status = 'RUNNING'""")
                        .param("lease", lease.toMillis())
                        .param("id", sweep.id())
                        .param("sequence", sweep.sequence())
                        .update()
                == 1;
    }

    @Override
    public boolean recordScope(
            Sweep sweep, Scope scope, int attempts, SweepOutcome outcome, UUID runId, String detail) {
        return jdbc.sql("""
                                INSERT INTO reconciliation_sweep_scope (sweep_id, sweep_sequence, tenant_id, book_id,
                                    attempts, outcome, run_id, detail)
                                SELECT :id, :sequence, :tenant, :book, :attempts, :outcome, :run, :detail
                                WHERE EXISTS (SELECT 1 FROM reconciliation_sweep
                                    WHERE id = :id AND sequence = :sequence AND status = 'RUNNING')""")
                        .param("id", sweep.id())
                        .param("sequence", sweep.sequence())
                        .param("tenant", scope.tenantId())
                        .param("book", scope.bookId())
                        .param("attempts", attempts)
                        .param("outcome", outcome.name())
                        .param("run", runId)
                        .param("detail", detail)
                        .update()
                == 1;
    }

    @Override
    public boolean finish(Sweep sweep, SweepStatus status) {
        return jdbc.sql("""
                                UPDATE reconciliation_sweep SET status = :status, finished_at = now()
                                WHERE id = :id AND sequence = :sequence AND status = 'RUNNING'""")
                        .param("status", status.name())
                        .param("id", sweep.id())
                        .param("sequence", sweep.sequence())
                        .update()
                == 1;
    }
}
