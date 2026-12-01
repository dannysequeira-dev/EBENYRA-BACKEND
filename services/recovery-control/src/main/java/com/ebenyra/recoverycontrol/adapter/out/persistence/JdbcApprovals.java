package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.domain.ApprovalStatement;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import com.ebenyra.recoverycontrol.domain.SignedApproval;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * An approval is read back from its stored statement, so that the columns beside it, which the
 * database indexes, never stand for what was signed.
 */
@Repository
public class JdbcApprovals implements Approvals {

    private final JdbcClient jdbc;

    public JdbcApprovals(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<KeptApproval> pending() {
        return jdbc.sql("SELECT * FROM approval WHERE state = 'PENDING' ORDER BY log_seq")
                .query(JdbcApprovals::approval)
                .list();
    }

    @Override
    public List<KeptApproval> consumed(UUID incident) {
        return jdbc.sql("SELECT * FROM approval WHERE state = 'CONSUMED' AND incident_id = :incident ORDER BY log_seq")
                .param("incident", incident)
                .query(JdbcApprovals::approval)
                .list();
    }

    @Override
    public boolean nonceUsed(String nonce) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM approval WHERE nonce = :nonce)")
                .param("nonce", nonce)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void keep(KeptApproval kept, long logSequence) {
        ApprovalStatement statement = kept.approval().statement();
        jdbc.sql("""
                        INSERT INTO approval (approval_id, incident_id, role, principal_id, key_id, key_version, nonce,
                            statement, signature, statement_digest, evidence_digest, expires_at, state, log_seq)
                        VALUES (:id, :incident, :role, :principal, :keyId, :keyVersion, :nonce, :statement,
                            :signature, :digest, :evidence, :expires, 'PENDING', :sequence)""")
                .param("id", kept.id())
                .param("incident", statement.incident())
                .param("role", statement.role().name())
                .param("principal", statement.principalId())
                .param("keyId", statement.key().keyId())
                .param("keyVersion", statement.key().version())
                .param("nonce", statement.nonce())
                .param("statement", statement.statement().bytes())
                .param("signature", Base64.getDecoder().decode(kept.approval().signature()))
                .param("digest", statement.digest())
                .param("evidence", statement.evidenceDigest())
                .param("expires", Timestamp.from(statement.expiresAt()))
                .param("sequence", logSequence)
                .update();
    }

    @Override
    public void markConsumed(UUID approvalId) {
        decide(approvalId, "CONSUMED", null);
    }

    @Override
    public void markVoid(UUID approvalId, String reason) {
        decide(approvalId, "VOID", reason);
    }

    private void decide(UUID approvalId, String state, String reason) {
        int updated = jdbc.sql("""
                        UPDATE approval SET state = :state, void_reason = CAST(:reason AS text)
                        WHERE approval_id = :id AND state = 'PENDING'""")
                .param("state", state)
                .param("reason", reason)
                .param("id", approvalId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The approval is no longer pending");
        }
    }

    private static KeptApproval approval(ResultSet row, int rowNumber) throws SQLException {
        return new KeptApproval(
                row.getObject("approval_id", UUID.class),
                new SignedApproval(
                        ApprovalStatement.parse(row.getBytes("statement")),
                        Base64.getEncoder().encodeToString(row.getBytes("signature"))));
    }
}
