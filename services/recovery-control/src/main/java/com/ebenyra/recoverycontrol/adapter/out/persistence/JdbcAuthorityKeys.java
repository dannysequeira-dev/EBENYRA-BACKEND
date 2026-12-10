package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.domain.AuthorityKey;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAuthorityKeys implements AuthorityKeys {

    private final JdbcClient jdbc;

    public JdbcAuthorityKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AuthorityKey> all() {
        return jdbc.sql("""
                        SELECT k.*, p.subject, p.role FROM authority_key k
                        JOIN principal p ON p.principal_id = k.principal_id
                        ORDER BY k.key_id, k.key_version""")
                .query((row, n) -> new AuthorityKey(
                        row.getString("principal_id"),
                        row.getString("subject"),
                        AuthorityRole.valueOf(row.getString("role")),
                        row.getString("key_id"),
                        row.getInt("key_version"),
                        Base64.getEncoder().encodeToString(row.getBytes("public_key")),
                        row.getString("key_digest"),
                        row.getTimestamp("not_before").toInstant(),
                        row.getTimestamp("not_after").toInstant()))
                .list();
    }

    @Override
    public void register(List<AuthorityKey> keys, int trustVersion) {
        for (AuthorityKey key : keys) {
            // An existing principal stays as it is: the domain refused any other role or subject,
            // and the unique subject refuses a second principal for one subject.
            jdbc.sql("""
                            INSERT INTO principal (principal_id, subject, role) VALUES (:principal, :subject, :role)
                            ON CONFLICT (principal_id) DO NOTHING""")
                    .param("principal", key.principalId())
                    .param("subject", key.subject())
                    .param("role", key.role().name())
                    .update();
            jdbc.sql("""
                            INSERT INTO authority_key (key_id, key_version, principal_id, public_key, key_digest,
                                not_before, not_after, trust_version)
                            VALUES (:id, :keyVersion, :principal, :publicKey, :digest, :notBefore, :notAfter,
                                :trustVersion)""")
                    .param("id", key.keyId())
                    .param("keyVersion", key.keyVersion())
                    .param("principal", key.principalId())
                    .param("publicKey", Base64.getDecoder().decode(key.publicKey()))
                    .param("digest", key.keyDigest())
                    .param("notBefore", Timestamp.from(key.notBefore()))
                    .param("notAfter", Timestamp.from(key.notAfter()))
                    .param("trustVersion", trustVersion)
                    .update();
        }
    }
}
