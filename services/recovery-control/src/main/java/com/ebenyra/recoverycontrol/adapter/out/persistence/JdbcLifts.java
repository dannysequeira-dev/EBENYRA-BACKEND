package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.recoverycontrol.application.port.Lifts;
import com.ebenyra.recoverycontrol.domain.KeptLiftApproval;
import com.ebenyra.recoverycontrol.domain.SignedLiftApproval;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * All SQL of the lifts. Everything is read back from its stored statement, so that the columns beside it, which the
 * database indexes, never stand for what was signed.
 */
@Repository
public class JdbcLifts implements Lifts {

    private final JdbcClient jdbc;

    public JdbcLifts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<LiftStatements.Request> latestRequest(UUID incident, String findingId) {
        return jdbc.sql("""
                        SELECT request FROM lift_request
                        WHERE incident_id = :incident AND finding_id = :finding
                        ORDER BY log_seq DESC LIMIT 1""")
                .param("incident", incident)
                .param("finding", findingId)
                .query((row, n) -> LiftStatements.Request.parse(row.getBytes("request")))
                .optional();
    }

    @Override
    public Optional<LiftStatements.Request> request(String requestDigest) {
        return jdbc.sql("SELECT request FROM lift_request WHERE request_digest = :digest")
                .param("digest", requestDigest)
                .query((row, n) -> LiftStatements.Request.parse(row.getBytes("request")))
                .optional();
    }

    @Override
    public void keepRequest(LiftStatements.Request request, long logSequence) {
        jdbc.sql("""
                        INSERT INTO lift_request (request_digest, incident_id, finding_id, request, quarantine_incident,
                            log_seq)
                        VALUES (:digest, :incident, :finding, :request, :quarantine, :sequence)""")
                .param("digest", request.digest())
                .param("incident", UUID.fromString(request.incident()))
                .param("finding", request.findingId())
                .param("request", request.bytes())
                .param("quarantine", UUID.fromString(request.quarantineIncident()))
                .param("sequence", logSequence)
                .update();
    }

    @Override
    public List<KeptLiftApproval> approvals(String requestDigest) {
        return jdbc.sql("SELECT * FROM lift_approval WHERE request_digest = :digest ORDER BY log_seq")
                .param("digest", requestDigest)
                .query((row, n) -> new KeptLiftApproval(
                        row.getObject("approval_id", UUID.class),
                        new SignedLiftApproval(
                                LiftStatements.Approval.parse(row.getBytes("statement")),
                                Base64.getEncoder().encodeToString(row.getBytes("signature")))))
                .list();
    }

    @Override
    public boolean nonceUsed(String nonce) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM lift_approval WHERE nonce = :nonce)")
                .param("nonce", nonce)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void keepApproval(KeptLiftApproval kept, long logSequence) {
        LiftStatements.Approval statement = kept.approval().statement();
        jdbc.sql("""
                        INSERT INTO lift_approval (approval_id, request_digest, role, principal_id, key_id, key_version,
                            nonce, statement, signature, statement_digest, expires_at, log_seq)
                        VALUES (:id, :request, :role, :principal, :keyId, :keyVersion, :nonce, :statement, :signature,
                            :digest, :expires, :sequence)""")
                .param("id", kept.id())
                .param("request", statement.requestDigest())
                .param("role", statement.role())
                .param("principal", statement.principal())
                .param("keyId", statement.keyId())
                .param("keyVersion", (int) statement.keyVersion())
                .param("nonce", statement.nonce())
                .param("statement", statement.bytes())
                .param("signature", Base64.getDecoder().decode(kept.approval().signature()))
                .param("digest", statement.digest())
                .param("expires", Timestamp.from(statement.expiresAt()))
                .param("sequence", logSequence)
                .update();
    }

    @Override
    public Optional<Authorized> authorizationOf(String findingId) {
        return jdbc.sql("SELECT statement, signature, applied_digest FROM lift_authorization"
                        + " WHERE finding_id = :finding")
                .param("finding", findingId)
                .query((row, n) -> new Authorized(
                        LiftStatements.Authorization.parse(row.getBytes("statement")),
                        Base64.getEncoder().encodeToString(row.getBytes("signature")),
                        row.getString("applied_digest")))
                .optional();
    }

    @Override
    public void keepAuthorization(Authorized authorization, long logSequence) {
        LiftStatements.Authorization statement = authorization.statement();
        jdbc.sql("""
                        INSERT INTO lift_authorization (incident_id, finding_id, request_digest, statement,
                            signature, authorization_digest, approvals_digest, log_seq)
                        VALUES (:incident, :finding, :request, :statement, :signature, :digest, :approvals,
                            :sequence)""")
                .param("incident", UUID.fromString(statement.incident()))
                .param("finding", statement.findingId())
                .param("request", statement.liftRequest())
                .param("statement", statement.bytes())
                .param("signature", Base64.getDecoder().decode(authorization.signature()))
                .param("digest", statement.digest())
                .param("approvals", statement.approvals())
                .param("sequence", logSequence)
                .update();
    }

    @Override
    public boolean markApplied(UUID incident, String findingId, String appliedDigest, long logSequence) {
        return jdbc.sql("""
                        UPDATE lift_authorization SET applied_digest = :digest, applied_log_seq = :sequence
                        WHERE incident_id = :incident AND finding_id = :finding AND applied_digest IS NULL""")
                        .param("digest", appliedDigest)
                        .param("sequence", logSequence)
                        .param("incident", incident)
                        .param("finding", findingId)
                        .update()
                == 1;
    }
}
