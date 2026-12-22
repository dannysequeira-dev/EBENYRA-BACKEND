package com.ebenyra.recoverycontrol.adapter.out.persistence;

import com.ebenyra.common.recoverytrust.SignedStatements;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.domain.CurrentTrust;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustRoots;
import com.ebenyra.recoverycontrol.domain.VerifiedTrustDocument;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Keys and signatures are stored as the bytes they encode. */
@Repository
public class JdbcTrustDocuments implements TrustDocuments {

    private final JdbcClient jdbc;

    public JdbcTrustDocuments(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CurrentTrust> latest() {
        return jdbc.sql("SELECT * FROM trust_document ORDER BY version DESC LIMIT 1")
                .query(JdbcTrustDocuments::current)
                .optional();
    }

    @Override
    public void keep(VerifiedTrustDocument verified, long logSequence) {
        SignedTrustDocument signed = verified.signed();
        jdbc.sql("""
                        INSERT INTO trust_document (version, digest, body, technical_root_key, financial_root_key,
                            technical_root_sig, financial_root_sig, log_seq)
                        VALUES (:version, :digest, :body, :technicalKey, :financialKey, :technicalSignature,
                            :financialSignature, :sequence)""")
                .param("version", verified.document().version())
                .param("digest", verified.document().digest())
                .param("body", signed.bytes())
                .param("technicalKey", decoded(signed.technicalRootKey()))
                .param("financialKey", decoded(signed.financialRootKey()))
                .param("technicalSignature", decoded(signed.technicalSignature()))
                .param("financialSignature", decoded(signed.financialSignature()))
                .param("sequence", logSequence)
                .update();
    }

    @Override
    public Optional<SignedTrustDocument> signed(int version) {
        return jdbc.sql("SELECT * FROM trust_document WHERE version = :version")
                .param("version", version)
                .query((row, n) -> new SignedTrustDocument(
                        encoded(row.getBytes("body")),
                        encoded(row.getBytes("technical_root_key")),
                        encoded(row.getBytes("technical_root_sig")),
                        encoded(row.getBytes("financial_root_key")),
                        encoded(row.getBytes("financial_root_sig"))))
                .optional();
    }

    private static String encoded(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static byte[] decoded(String base64) {
        return Base64.getDecoder().decode(base64);
    }

    private static CurrentTrust current(ResultSet row, int rowNumber) throws SQLException {
        TrustDocument document = TrustDocument.parse(row.getBytes("body"));
        TrustRoots signers = new TrustRoots(
                fingerprint(row.getBytes("technical_root_key")), fingerprint(row.getBytes("financial_root_key")));
        return new CurrentTrust(
                row.getInt("version"), row.getString("digest"), signers, document.nextRoots(), row.getLong("log_seq"));
    }

    private static String fingerprint(byte[] key) {
        return SignedStatements.keyDigest(Base64.getEncoder().encodeToString(key));
    }
}
