package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.tenancypolicy.domain.Canonical;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** Locks against recovery, the security epoch, closed mode and the database guards (A-AUT-19, A-REC-01, 08). */
class IdentityRecoveryIT {

    private final IdentityStack stack = IdentityStack.shared();

    @Test
    void aLockedOrDisabledSubjectGetsTheUsualAnswerAndNothingChanges() {
        var brand = IdentityStack.brand();
        for (String state : new String[] {"LOCKED", "DISABLED", "RECOVERY_HOLD"}) {
            String email = stack.player(brand);
            String session = stack.session(brand, email);
            stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
            String before = mail(email, "RECOVER", 0).token();
            UUID subject = UUID.fromString(subjectOf(email));
            IdentityStack.asOwner("UPDATE subject SET state = '" + state + "' WHERE id = '" + subject + "'");

            var answer = stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.text("status")).isEqualTo("ACCEPTED");
            assertThat(stack.post(
                                    "/recoveries/completions",
                                    body("host", brand.host(), "token", before, "password", "an attempted new phrase"))
                            .code())
                    .isEqualTo("TOKEN_INVALID");
            assertThat(stack.signIn(brand, email, IdentityStack.PASSWORD).status())
                    .isEqualTo(403);
            assertThat(stack.current(brand, session, false).status()).isEqualTo(403);
            assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", subject))
                    .isEqualTo(state);
            IdentityStack.pause(200);
            assertThat(IdentityStack.MAILBOX.stream()
                            .filter(m -> m.recipient().equals(email) && m.kind().equals("RECOVER")))
                    .hasSize(1);
        }
    }

    /**
     * C3 clarification 15: a new epoch admits only status and the import, and what S01 holds of the time after the
     * backup restricts again; nothing of it unlocks.
     */
    @Test
    void aNewEpochAdmitsNothingUntilWhatTheBackupLostIsImported() {
        var lostLock = AuthorityFixture.staff();
        var lostDisabling = AuthorityFixture.staff();
        var lockLifted = AuthorityFixture.staff();
        var knownLock = AuthorityFixture.staff();
        var lostEnabling = AuthorityFixture.staff();
        UUID kept = AuthorityFixture.template(lostEnabling, UUID.randomUUID(), "a010", "TENANT", null);
        UUID tenant = UUID.randomUUID();
        long epoch = count("SELECT epoch FROM security_epoch");
        IdentityStack.DIRECTORY.down = true;
        try {
            IdentityStack.asOwner("UPDATE security_epoch SET epoch = " + (epoch + 1));
            var refused = stack.post("/sessions/current", body("handle", lostLock.handle()));
            assertThat(refused.status() + " " + refused.code()).isEqualTo("503 IMPORT_PENDING");
            assertThat(IdentityStack.call(stack.service, IdentityStack.EDGE, "GET", "/status", null)
                            .body()
                            .path("importPending")
                            .asBoolean())
                    .isTrue();

            long lost = 1_000_000;
            IdentityStack.DIRECTORY.subjectSecurity = IdentityStack.JSON.writeValueAsString(Map.of(
                    "facts",
                    List.of(
                            fact(lostLock.subject(), "SubjectLocked", epoch, lost),
                            fact(lostDisabling.subject(), "SubjectDisabled", epoch, lost + 1),
                            fact(lockLifted.subject(), "SubjectLocked", epoch, lost + 2),
                            fact(lockLifted.subject(), "SubjectUnlocked", epoch, lost + 3),
                            fact(knownLock.subject(), "SubjectLocked", epoch, 0),
                            fact(lostEnabling.subject(), "SubjectDisabled", epoch, lost + 4),
                            fact(lostEnabling.subject(), "SubjectEnabled", epoch, lost + 5)),
                    "keys",
                    List.of(Map.of("tenantId", tenant, "version", 3, "fingerprint", "a".repeat(64))),
                    "marks",
                    List.of(tenant),
                    "witness",
                    witness(1, epoch, lost + 5, false)));
        } finally {
            IdentityStack.DIRECTORY.down = false;
        }
        for (int i = 0; i < 50 && count("SELECT imported_epoch FROM identity_head") != epoch + 1; i++) {
            IdentityStack.pause(100);
        }

        assertThat(count("SELECT imported_epoch FROM identity_head")).isEqualTo(epoch + 1);
        assertThat(state(lostLock.subject())).isEqualTo("LOCKED");
        assertThat(state(lostDisabling.subject())).isEqualTo("DISABLED");
        // A lost unlock keeps nothing usable from before it (C4 clarification 5).
        assertThat(state(lockLifted.subject())).isEqualTo("LOCKED");
        assertThat(state(knownLock.subject())).isEqualTo("RECOVERY_HOLD");
        // A lost enabling disables nobody; the grants wait for their tenant, as the enabling left them.
        assertThat(state(lostEnabling.subject())).isEqualTo("RECOVERY_HOLD");
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND NOT confirmed", kept))
                .isOne();
        assertThat(count("SELECT count(*) FROM tenant_access WHERE tenant_id = ? AND marked_at IS NOT NULL", tenant))
                .isOne();
        assertThat(count("SELECT version FROM recovery_key_witness WHERE tenant_id = ?", tenant))
                .isEqualTo(3);
        assertThat(stack.post("/sessions/current", body("handle", lostLock.handle()))
                        .status())
                .isEqualTo(403);
    }

    /** ADR-032: nothing witnessed, a copy that ends before the backup does, or an alarm: the import waits. */
    @Test
    void aCopyThatFallsShortKeepsTheImportPendingUntilBothKeysSayOtherwise() {
        var brand = IdentityStack.brand();
        stack.session(brand, stack.player(brand));
        long epoch = count("SELECT epoch FROM security_epoch");
        long head = count("SELECT fact_position FROM identity_head");
        IdentityStack.DIRECTORY.down = true;
        IdentityStack.asOwner("UPDATE security_epoch SET epoch = " + (epoch + 1));
        try {
            for (Map<String, Object> short_ : List.of(
                    witness(0, epoch, head, false),
                    witness(1, epoch, head - 1, false),
                    witness(1, epoch - 1, head, false),
                    witness(1, epoch, head, true))) {
                IdentityStack.DIRECTORY.subjectSecurity = copy(short_);
                IdentityStack.DIRECTORY.down = false;
                IdentityStack.pause(700);
                assertThat(count("SELECT imported_epoch FROM identity_head"))
                        .as(short_.toString())
                        .isEqualTo(epoch);
                assertThat(stack.post("/sessions/current", body("handle", "none"))
                                .code())
                        .isEqualTo("IMPORT_PENDING");
                IdentityStack.DIRECTORY.down = true;
            }
            IdentityStack.DIRECTORY.subjectSecurity = copy(witness(0, 0, 0, false));
            IdentityStack.DIRECTORY.down = false;
            String text = "purpose=IMPORT_OVERRIDE\nenvironment=test\ndeployment=e2e\nepoch=" + (epoch + 1) + "\nid="
                    + UUID.randomUUID() + "\nexpires="
                    + IdentityStack.CLOCK.instant().plusSeconds(3600);
            String one = sign(IdentityStack.AUTHORITY_ONE, text);
            String two = sign(IdentityStack.AUTHORITY_TWO, text);

            assertThat(override(text, one, one).code()).isEqualTo("STATEMENT_REFUSED");
            var wrongPurpose = text.replace("IMPORT_OVERRIDE", "REPLACEMENT");
            assertThat(override(
                                    wrongPurpose,
                                    sign(IdentityStack.AUTHORITY_ONE, wrongPurpose),
                                    sign(IdentityStack.AUTHORITY_TWO, wrongPurpose))
                            .code())
                    .isEqualTo("STATEMENT_REFUSED");
            assertThat(count("SELECT imported_epoch FROM identity_head")).isEqualTo(epoch);

            var imported = override(text, one, two);
            assertThat(imported.status()).as(imported.body().toString()).isEqualTo(200);
            assertThat(count("SELECT imported_epoch FROM identity_head")).isEqualTo(epoch + 1);
            assertThat(count(
                            "SELECT count(*) FROM auth_audit WHERE operation = 'epoch.import.override' AND epoch = ? "
                                    + "AND reason_code LIKE '%shortfall=NOTHING_WITNESSED%'",
                            epoch + 1))
                    .isOne();
            assertThat(override(text, one, two).code()).isEqualTo("IMPORT_NOT_PENDING");
        } finally {
            IdentityStack.DIRECTORY.subjectSecurity = IdentityStack.StubDirectory.COPY_COMPLETE;
            IdentityStack.DIRECTORY.down = false;
        }
    }

    private IdentityStack.Response override(String text, String first, String second) {
        return IdentityStack.call(
                stack.service,
                IdentityStack.BOOTSTRAP,
                "POST",
                "/import-override",
                body("statement", text, "firstSignature", first, "secondSignature", second, "source", source()));
    }

    private static String sign(KeyPair pair, String text) {
        try {
            Signature signature = Signature.getInstance("Ed25519");
            signature.initSign(pair.getPrivate());
            signature.update(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Map<String, Object> witness(long number, long factsEpoch, long factsPosition, boolean alarm) {
        return Map.of(
                "epoch",
                factsEpoch,
                "number",
                number,
                "factsEpoch",
                factsEpoch,
                "factsPosition",
                factsPosition,
                "copiedAt",
                "2027-01-01T00:00:00Z",
                "alarm",
                alarm);
    }

    private static String copy(Map<String, Object> witness) {
        return IdentityStack.JSON.writeValueAsString(
                Map.of("facts", List.of(), "keys", List.of(), "marks", List.of(), "witness", witness));
    }

    private static Map<String, Object> fact(UUID subject, String type, long epoch, long position) {
        return Map.of("subjectId", subject, "type", type, "epoch", epoch, "position", position);
    }

    private static String state(UUID subject) {
        return IdentityStack.value("SELECT state FROM subject WHERE id = ?", subject);
    }

    @Test
    void theDatabaseKeepsAuditFactsAndTheEpochFromTheRuntimeRole() {
        var brand = IdentityStack.brand();
        // A live session: only an ended one may be removed.
        stack.session(brand, stack.player(brand));
        for (String statement : new String[] {
            "UPDATE security_epoch SET epoch = 9",
            "UPDATE security_epoch SET id = 1",
            "UPDATE auth_audit SET outcome = 'DONE'",
            "DELETE FROM auth_audit",
            "DELETE FROM fact",
            "DELETE FROM session",
            "UPDATE realm SET tenant_id = gen_random_uuid()",
            "CREATE TABLE shadow (id int)"
        }) {
            assertThatThrownBy(() -> IdentityStack.as("app", statement))
                    .as(statement)
                    .isInstanceOf(SQLException.class);
        }
    }

    /** The encodings of producer and reader are the same (F012-06). */
    @Test
    void theDirectoryEncodingOfS02IsThatOfS01() {
        Map<String, String> record = Map.of("state", "ACTIVE", "name", "Ünïcode \uD83D\uDE00", "value.0", "");
        String origin = Canonical.origin(7);
        assertThat(com.ebenyra.identity.domain.Canonical.origin(7)).isEqualTo(origin);
        assertThat(com.ebenyra.identity.domain.Canonical.chain(origin, 7, 1, "BOOK", "id", record))
                .isEqualTo(Canonical.chain(origin, 7, 1, "BOOK", "id", record));
    }

    /**
     * A restored database: the operator raises the floor first. The last test of the suite raises the epoch, so it puts
     * every other session of the shared database out of use; it opens its own service.
     */
    @Test
    void aNewEpochVoidsSessionsAndTokensAndHoldsSubjects() {
        var brand = IdentityStack.brand();
        String email = stack.player(brand);
        String session = stack.session(brand, email);
        stack.post("/recoveries", body("host", brand.host(), "email", email, "source", source()));
        String token = mail(email, "RECOVER", 0).token();
        String pending = email();
        stack.register(brand, pending);
        String verification = mail(pending, "VERIFY", 0).token();
        long epoch = count("SELECT epoch FROM security_epoch");

        try (ConfigurableApplicationContext restored = IdentityStack.start(epoch + 1)) {
            // The stored epoch is below the floor: closed.
            assertThat(IdentityStack.call(
                                    restored,
                                    IdentityStack.EDGE,
                                    "POST",
                                    "/sessions/current",
                                    body("handle", session, "host", brand.host()))
                            .code())
                    .isEqualTo("CLOSED_MODE");
            assertThat(IdentityStack.call(restored, IdentityStack.EDGE, "GET", "/status", null)
                            .body()
                            .path("closed")
                            .asBoolean())
                    .isTrue();

            IdentityStack.asOwner("UPDATE security_epoch SET epoch = " + (epoch + 1));
            IdentityStack.pause(1_500);

            for (var answer : new IdentityStack.Response[] {
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/sessions/current",
                        body("handle", session, "host", brand.host())),
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/recoveries/completions",
                        body(
                                "host",
                                brand.host(),
                                "token",
                                token,
                                "password",
                                "an attempted new phrase",
                                "source",
                                source())),
                IdentityStack.call(
                        restored,
                        IdentityStack.EDGE,
                        "POST",
                        "/verifications",
                        body(
                                "host",
                                brand.host(),
                                "token",
                                verification,
                                "password",
                                "an attempted new phrase",
                                "acceptTerms",
                                true,
                                "source",
                                source()))
            }) {
                assertThat(answer.status()).as(answer.body().toString()).isIn(403, 409);
            }
            assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", UUID.fromString(subjectOf(email))))
                    .isEqualTo("RECOVERY_HOLD");
            assertThat(count("SELECT count(*) FROM session WHERE ended_at IS NULL"))
                    .isZero();
        }
        assertThatThrownBy(() -> IdentityStack.start(0)).hasStackTraceContaining("security-epoch-floor");
    }
}
