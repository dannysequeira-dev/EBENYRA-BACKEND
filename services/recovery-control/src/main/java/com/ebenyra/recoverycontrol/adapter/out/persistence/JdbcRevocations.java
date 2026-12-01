package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.Revocations;
import com.ebenyra.recoverycontrol.domain.KeyReference;
import com.ebenyra.recoverycontrol.domain.RevocationStatement;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcRevocations implements Revocations {

    private final JdbcClient jdbc;

    public JdbcRevocations(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<KeyReference> revoked() {
        return jdbc
                .sql("SELECT key_id, key_version FROM key_revocation")
                .query((row, n) -> new KeyReference(row.getString("key_id"), row.getInt("key_version")))
                .list()
                .stream()
                .collect(Collectors.toSet());
    }

    @Override
    public boolean recorded(KeyReference key, RevocationStatement.Reason reason) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM key_revocation
                            WHERE key_id = :id AND key_version = :version AND reason = :reason)""")
                .param("id", key.keyId())
                .param("version", key.version())
                .param("reason", reason.name())
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<String> statementWithNonce(String nonce) {
        return jdbc.sql("SELECT encode(sha256(statement), 'hex') FROM key_revocation WHERE nonce = :nonce")
                .param("nonce", nonce)
                .query(String.class)
                .optional();
    }

    @Override
    public void keep(RevocationStatement statement, String signature, long logSequence) {
        jdbc.sql("""
                        INSERT INTO key_revocation (key_id, key_version, reason, effective_at, statement, signature,
                            nonce, log_seq)
                        VALUES (:id, :version, :reason, :effective, :statement, :signature, :nonce, :sequence)""")
                .param("id", statement.key().keyId())
                .param("version", statement.key().version())
                .param("reason", statement.reason().name())
                .param("effective", Timestamp.from(statement.effectiveAt()))
                .param("statement", statement.statement().bytes())
                .param("signature", Base64.getDecoder().decode(signature))
                .param("nonce", statement.nonce())
                .param("sequence", logSequence)
                .update();
    }
}
