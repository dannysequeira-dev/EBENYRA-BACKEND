package com.ebenyra.recoverycontrol;

import static com.ebenyra.recoverycontrol.TrustFixtures.block;
import static com.ebenyra.recoverycontrol.TrustFixtures.document;
import static com.ebenyra.recoverycontrol.TrustFixtures.signed;
import static com.ebenyra.recoverycontrol.TrustFixtures.signer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.SignedStatements;
import com.ebenyra.recoverycontrol.TrustFixtures.Block;
import com.ebenyra.recoverycontrol.TrustFixtures.Signer;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The trust registry over HTTP and its database. It needs a registry without any document, which the
 * local gate provides: it starts a fresh control cluster for every run.
 */
class TrustRegistryIT {

    private static final Signer TECHNICAL_ROOT = signer();
    private static final Signer FINANCIAL_ROOT = signer();
    private static final Block ALICE = block("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", 1, signer());
    private static final Block BOB = block("bob", "subject-b", AuthorityRole.FINANCIAL, "key-b", 1, signer());

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private static ConfigurableApplicationContext service;

    @BeforeAll
    static void startService() {
        service = ControlCluster.start("sandbox", TECHNICAL_ROOT.fingerprint(), FINANCIAL_ROOT.fingerprint());
    }

    @AfterAll
    static void stopService() {
        service.close();
        HTTP.close();
    }

    private record Answer(int status, JsonNode body) {
        String text(String field) {
            return body.get(field).asString();
        }
    }

    private static Answer submit(String token, SignedTrustDocument document) {
        URI uri = URI.create("http://127.0.0.1:"
                + service.getEnvironment().getProperty("local.server.port")
                + "/v1/recovery-control/trust-documents");
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(document)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), JSON.readTree(response.body()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Answer submit(byte[] document) {
        return submit(ControlCluster.TRUST_OPERATOR, signed(document, TECHNICAL_ROOT, FINANCIAL_ROOT));
    }

    private static void assertRefused(Answer answer, int status, String code) {
        assertThat(answer.status()).as(answer.body().toString()).isEqualTo(status);
        assertThat(answer.text("code")).isEqualTo(code);
    }

    private static List<String> rows(String sql) throws SQLException {
        try (Connection connection = ControlCluster.connect("control_app");
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) {
                rows.add(result.getString(1));
            }
            return rows;
        }
    }

    private static List<String> registryState() throws SQLException {
        List<String> state = new ArrayList<>();
        state.addAll(rows("SELECT concat('documents ', count(*)) FROM trust_document"));
        state.addAll(rows("SELECT concat('keys ', count(*)) FROM authority_key"));
        state.addAll(rows("SELECT concat('principals ', count(*)) FROM principal"));
        state.addAll(rows("SELECT concat('entries ', count(*)) FROM control_log WHERE kind = 'TRUST_DOCUMENT'"));
        state.addAll(rows("SELECT concat('head ', trust_version, ' ', phase, ' ', epoch) FROM control_head"));
        return state;
    }

    private static String digest(byte[] document) {
        return HexFormat.of().formatHex(Digests.sha256(document));
    }

    @Test
    void onlyDoublySignedSuccessorsEnterTheRegistry() throws Exception {
        byte[] first = document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB));

        assertRefused(submit(null, signed(first, TECHNICAL_ROOT, FINANCIAL_ROOT)), 401, "UNAUTHENTICATED");
        SignedTrustDocument one = signed(first, TECHNICAL_ROOT, FINANCIAL_ROOT);
        assertRefused(
                submit(
                        ControlCluster.TRUST_OPERATOR,
                        new SignedTrustDocument(
                                one.document(),
                                one.technicalRootKey(),
                                one.technicalSignature(),
                                one.financialRootKey(),
                                one.technicalSignature())),
                403,
                "RECOVERY_AUTHORIZATION_INVALID");
        assertRefused(
                submit(document("elsewhere", 1, TrustDocument.NO_PREVIOUS, List.of(ALICE, BOB), Optional.empty())),
                400,
                "INVALID_TRUST_DOCUMENT");
        assertThat(rows("SELECT concat(count(*)) FROM trust_document")).containsExactly("0");

        Answer accepted = submit(first);
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        assertThat(accepted.text("digest")).isEqualTo(digest(first));
        List<String> afterFirst = registryState();
        assertThat(afterFirst).containsExactly("documents 1", "keys 2", "principals 2", "entries 1", "head 1 LEGACY 0");

        // Repeating it answers the same and writes nothing.
        assertThat(submit(first).body()).isEqualTo(accepted.body());
        assertThat(registryState()).isEqualTo(afterFirst);

        assertRefused(submit(document(1, TrustDocument.NO_PREVIOUS, List.of(ALICE))), 409, "TRUST_VERSION_CONFLICT");

        Block rotated = block("alice", "subject-a", AuthorityRole.TECHNICAL, "key-a", 2, signer());
        byte[] second = document(2, digest(first), List.of(ALICE, rotated, BOB));
        assertThat(submit(second).status()).isEqualTo(200);
        List<String> afterSecond = registryState();
        assertThat(afterSecond)
                .containsExactly("documents 2", "keys 3", "principals 2", "entries 2", "head 2 LEGACY 0");

        assertRefused(submit(first), 409, "TRUST_VERSION_CONFLICT");
        // A registered key under another name is refused although this document alone is fine.
        assertRefused(
                submit(document(
                        3,
                        digest(second),
                        List.of(block("carol", "subject-c", AuthorityRole.FINANCIAL, "key-c", 1, signer())
                                .withPublicKey(ALICE.publicKey())))),
                400,
                "INVALID_TRUST_DOCUMENT");
        assertThat(registryState()).isEqualTo(afterSecond);

        theStoredDocumentCanBeVerifiedAgain(second);
        onlyOneOfTwoConcurrentSuccessorsWins(digest(second));
    }

    private static void theStoredDocumentCanBeVerifiedAgain(byte[] expected) throws SQLException {
        try (Connection connection = ControlCluster.connect("control_app");
                Statement statement = connection.createStatement();
                ResultSet stored = statement.executeQuery("SELECT * FROM trust_document WHERE version = 2")) {
            assertThat(stored.next()).isTrue();
            assertThat(stored.getBytes("body")).isEqualTo(expected);
            for (String root : List.of("technical", "financial")) {
                assertThat(SignedStatements.verifies(
                                expected,
                                Base64.getEncoder().encodeToString(stored.getBytes(root + "_root_sig")),
                                Base64.getEncoder().encodeToString(stored.getBytes(root + "_root_key"))))
                        .isTrue();
            }
        }
    }

    private static void onlyOneOfTwoConcurrentSuccessorsWins(String previous) throws SQLException {
        List<CompletableFuture<Integer>> attempts = List.of(List.of(ALICE, BOB), List.of(BOB)).stream()
                .map(blocks -> document(3, previous, blocks))
                .map(bytes -> CompletableFuture.supplyAsync(() -> submit(bytes).status()))
                .toList();

        assertThat(attempts.stream().map(CompletableFuture::join)).containsExactlyInAnyOrder(200, 409);
        assertThat(rows("SELECT concat(count(*)) FROM trust_document")).containsExactly("3");
        assertThat(rows("SELECT concat(count(*)) FROM control_log WHERE kind = 'TRUST_DOCUMENT'"))
                .containsExactly("3");
    }

    @Test
    void anythingButTheSandboxRefusesToStart() {
        assertThatThrownBy(() -> ControlCluster.start(
                                "production", TECHNICAL_ROOT.fingerprint(), FINANCIAL_ROOT.fingerprint())
                        .close())
                .hasStackTraceContaining("Only the sandbox environment may start");
    }

    @Test
    void oneRootForBothAuthoritiesRefusesToStart() {
        assertThatThrownBy(() -> ControlCluster.start(
                                "sandbox", TECHNICAL_ROOT.fingerprint(), TECHNICAL_ROOT.fingerprint())
                        .close())
                .hasStackTraceContaining("No root may be accepted for both authorities");
    }
}
