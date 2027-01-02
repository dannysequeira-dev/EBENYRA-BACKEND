package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.BOOTSTRAP;
import static com.ebenyra.identitye2e.IdentityStack.PASSWORD;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static com.ebenyra.identitye2e.IdentityStack.email;
import static com.ebenyra.identitye2e.IdentityStack.mail;
import static com.ebenyra.identitye2e.IdentityStack.source;
import static com.ebenyra.identitye2e.IdentityStack.subjectOf;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.identity.adapter.out.crypto.Ed25519AuthorityKeys;
import com.ebenyra.identity.application.Bootstrap;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Invitations, the governed bootstrap and the feed of facts (A-STF-11, A-REC-09). */
class InvitationIT {

    private final IdentityStack stack = IdentityStack.shared();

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

    private static String statement(String purpose, Duration life, List<String> emails, List<String> locks) {
        StringBuilder text = new StringBuilder("purpose=" + purpose + "\nenvironment=test\ndeployment=e2e\nepoch="
                + IdentityStack.value("SELECT epoch FROM security_epoch") + "\nid=" + UUID.randomUUID() + "\nexpires="
                + IdentityStack.CLOCK.instant().plus(life));
        emails.forEach(value -> text.append("\nemail=").append(value));
        locks.forEach(value -> text.append("\nlock=").append(value));
        return text.toString();
    }

    private IdentityStack.Response apply(String text, String first, String second) {
        return IdentityStack.call(
                stack.service,
                BOOTSTRAP,
                "POST",
                "/bootstrap",
                body("statement", text, "firstSignature", first, "secondSignature", second, "source", source()));
    }

    private IdentityStack.Response apply(String text) {
        return apply(text, sign(IdentityStack.AUTHORITY_ONE, text), sign(IdentityStack.AUTHORITY_TWO, text));
    }

    private record Prepared(String token, byte[] secret) {
        String code() {
            return Factor.code(secret);
        }
    }

    private Prepared prepare(String address, int index) {
        String token = mail(address, "INVITED", index).token();
        var prepared = stack.post("/invitations/preparation", body("token", token));
        assertThat(prepared.status()).as(prepared.body().toString()).isEqualTo(200);
        assertThat(prepared.text("email")).isEqualTo(address);
        return new Prepared(token, decode(prepared.text("secret")));
    }

    private IdentityStack.Response accept(Prepared prepared, String code) {
        return stack.post(
                "/invitations/acceptance", body("token", prepared.token(), "password", PASSWORD, "code", code));
    }

    /** A member of staff with a password, a factor and a session. */
    private String inviter() {
        String session = StaffFixture.session(Duration.ZERO);
        var enrolment = stack.post("/factors/totp", body("handle", session));
        var confirmed = stack.post(
                "/factors/totp/confirmation",
                body("handle", session, "code", Factor.code(decode(enrolment.text("secret")))));
        assertThat(confirmed.status()).as(confirmed.body().toString()).isEqualTo(200);
        String handle = confirmed.text("handle");
        inviterGrant = AuthorityFixture.template(staffOf(handle), org().tenant(), "a012", "BOOK", org().book());
        return handle;
    }

    private static AuthorityFixture.Org org;
    private java.util.UUID inviterGrant;

    private static synchronized AuthorityFixture.Org org() {
        if (org == null) {
            org = AuthorityFixture.org();
        }
        return org;
    }

    private static AuthorityFixture.Staff staffOf(String handle) {
        return new AuthorityFixture.Staff(
                UUID.fromString(IdentityStack.value(
                        "SELECT subject_id FROM session WHERE handle_digest = ?", TenancyStack.sha(handle))),
                null,
                handle);
    }

    private IdentityStack.Response invite(String handle, String address) {
        var support = body("role", AuthorityFixture.role("a01e"), "scope", "BOOK", "scopeId", org().book());
        return stack.post(
                "/invitations",
                body("handle", handle, "email", address, "tenantId", org().tenant(), "grants", List.of(support)));
    }

    @Test
    void theBootstrapNeedsBothKeysRunsOnceAndIsReplacedOnlyWhenAdministratorsAreMissing() {
        String first = email();
        String second = email();
        String text = statement("BOOTSTRAP", Duration.ofHours(1), List.of(first, second), List.of());
        String one = sign(IdentityStack.AUTHORITY_ONE, text);
        String two = sign(IdentityStack.AUTHORITY_TWO, text);
        long invitations = count("SELECT count(*) FROM invitation");

        for (String[] wrong : new String[][] {{one, one}, {two, one}, {one, null}}) {
            assertThat(apply(text, wrong[0], wrong[1]).code()).isEqualTo("STATEMENT_REFUSED");
        }
        assertThat(apply(text.replace(first, email()), one, two).code()).isEqualTo("STATEMENT_REFUSED");
        for (String bad : new String[] {
            statement("BOOTSTRAP", Duration.ofHours(25), List.of(first, second), List.of()),
            statement("BOOTSTRAP", Duration.ofHours(-1), List.of(first, second), List.of()),
            statement("BOOTSTRAP", Duration.ofHours(1), List.of(first, first), List.of()),
            text.replace("deployment=e2e", "deployment=other"),
            text.replaceFirst("epoch=\\d+", "epoch=999")
        }) {
            assertThat(apply(bad).code()).as(bad).isEqualTo("STATEMENT_REFUSED");
        }
        assertThat(count("SELECT count(*) FROM invitation")).isEqualTo(invitations);

        var applied = apply(text);
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(apply(text).code()).isEqualTo("STATEMENT_REFUSED");
        assertThat(apply(statement("BOOTSTRAP", Duration.ofHours(1), List.of(email(), email()), List.of()))
                        .code())
                .isEqualTo("STATEMENT_REFUSED");
        assertThat(stack.service.getBean(Bootstrap.class).recentUses()).isOne();

        Prepared a = prepare(first, 0);
        assertThat(accept(a, "000000".equals(a.code()) ? "000001" : "000000").code())
                .isEqualTo("CODE_REFUSED");
        var accepted = accept(a, a.code());
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        assertThat(accepted.body().path("recoveryCodes")).hasSize(10);
        assertThat(accept(a, a.code()).status()).isNotEqualTo(200);
        Prepared b = prepare(second, 0);
        assertThat(accept(b, b.code()).status()).isEqualTo(200);

        // With two usable administrators nothing is replaced.
        String lost = subjectOf(first);
        String third = email();
        assertThat(apply(statement("REPLACEMENT", Duration.ofHours(1), List.of(third), List.of(lost)))
                        .code())
                .isEqualTo("STATEMENT_REFUSED");
        IdentityStack.asOwner("UPDATE subject SET state = 'DISABLED' WHERE id = '" + subjectOf(second) + "'");
        // Only an administrator may be named for locking.
        var brand = IdentityStack.brand();
        String player = subjectOf(stack.player(brand));
        assertThat(apply(statement("REPLACEMENT", Duration.ofHours(1), List.of(third), List.of(player)))
                        .code())
                .isEqualTo("STATEMENT_REFUSED");
        assertThat(apply(statement("REPLACEMENT", Duration.ofHours(1), List.of(third), List.of(lost)))
                        .status())
                .isEqualTo(200);
        assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", UUID.fromString(lost)))
                .isEqualTo("LOCKED");
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'SubjectLocked' "
                                + "AND actor_kind = 'AUTHORITY'",
                        UUID.fromString(lost)))
                .isOne();
        Prepared c = prepare(third, 0);
        assertThat(accept(c, c.code()).status()).isEqualTo(200);

        // A reset of somebody who is staff already ends the sessions, says so and tells the person.
        Member member = member();
        String session = signIn(member);
        String id = subjectOf(member.email());
        UUID earlier = AuthorityFixture.template(
                new AuthorityFixture.Staff(UUID.fromString(id), null, null), UUID.randomUUID(), "a010", "TENANT", null);
        assertThat(apply(statement("REPLACEMENT", Duration.ofHours(1), List.of(member.email()), List.of()))
                        .status())
                .isEqualTo(200);
        Prepared reset = prepare(member.email(), 1);
        assertThat(accept(reset, reset.code()).status()).isEqualTo(200);
        assertThat(stack.current(null, session, false).status()).isNotEqualTo(200);
        // Whoever takes the methods of a person over does not get the authority that the person held.
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND NOT confirmed", earlier))
                .isOne();
        assertThat(count(
                        "SELECT count(*) FROM access_grant WHERE subject_id = ? AND tenant_id IS NULL AND confirmed "
                                + "AND revoked_at IS NULL",
                        UUID.fromString(id)))
                .isOne();
        assertThat(count(
                        "SELECT count(*) FROM fact WHERE aggregate_id = ? AND event_type = 'SessionsRevoked' "
                                + "AND payload LIKE '%CREDENTIAL_CHANGED%'",
                        UUID.fromString(id)))
                .isOne();
        assertThat(mail(member.email(), "METHOD_CHANGED", 0).token()).isEmpty();
    }

    /** A member of staff as the deployed path makes one: invited, then accepted with a password and a factor. */
    private record Member(String email, byte[] secret, List<String> recovery) {}

    private Member member() {
        String address = email();
        assertThat(invite(inviter(), address).status()).isEqualTo(200);
        Prepared prepared = prepare(address, 0);
        var accepted = accept(prepared, prepared.code());
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        List<String> recovery = new ArrayList<>();
        accepted.body().path("recoveryCodes").forEach(value -> recovery.add(value.asString("")));
        return new Member(address, prepared.secret(), recovery);
    }

    /** The handle after password and second factor; a recovery code if one is given. */
    private String factorStep(Member member, String recoveryCode) {
        IdentityStack.CLOCK.advance(Duration.ofSeconds(60));
        IdentityStack.awaitDirectory();
        var first = stack.signIn(null, member.email(), PASSWORD);
        assertThat(first.text("status")).as(first.body().toString()).isEqualTo("FACTOR_REQUIRED");
        var second = stack.post(
                "/sessions/factor",
                body(
                        "challenge",
                        first.text("challenge"),
                        "code",
                        recoveryCode == null ? Factor.code(member.secret()) : null,
                        "recoveryCode",
                        recoveryCode));
        assertThat(second.status()).as(second.body().toString()).isEqualTo(200);
        return second.text("handle");
    }

    private String signIn(Member member) {
        return factorStep(member, null);
    }

    private IdentityStack.Response options(String handle) {
        return stack.post("/factors/passkeys/options", body("handle", handle));
    }

    private IdentityStack.Response register(String handle, Authenticator authenticator) {
        var options = options(handle);
        assertThat(options.status()).as(options.body().toString()).isEqualTo(200);
        String challenge = options.text("challenge");
        return stack.post(
                "/factors/passkeys",
                body("handle", handle, "challenge", challenge, "credential", authenticator.create(challenge)));
    }

    @Test
    void anInvitedPersonWithTotpAddsAPasskeyAndKeepsTheFactor() {
        Member member = member();
        String handle = signIn(member);

        var registered = register(handle, new Authenticator());

        assertThat(registered.status()).as(registered.body().toString()).isEqualTo(200);
        assertThat(registered.body().path("recoveryCodes")).isEmpty();
        // TOTP still signs in; with a passkey enrolled that L2 session may not add another one.
        String again = signIn(member);
        assertThat(options(again).code()).isEqualTo("STEP_UP_REQUIRED");

        Member other = member();
        String old = signIn(other);
        IdentityStack.CLOCK.advance(Duration.ofMinutes(6));
        IdentityStack.awaitDirectory();
        assertThat(options(old).code()).isEqualTo("STEP_UP_REQUIRED");
    }

    @Test
    void aRefusedPasskeyOfARecoverySessionTakesNoFactorAway() {
        Authenticator taken = new Authenticator();
        assertThat(register(StaffFixture.session(Duration.ZERO), taken).status())
                .isEqualTo(200);
        Member member = member();
        String restricted = factorStep(member, member.recovery().getFirst());

        // The credential belongs to another person: nothing is stored and nothing is dropped.
        assertThat(register(restricted, taken).code()).isEqualTo("CODE_REFUSED");
        signIn(member);

        var replaced = register(factorStep(member, member.recovery().get(1)), new Authenticator());
        assertThat(replaced.status()).as(replaced.body().toString()).isEqualTo(200);
        assertThat(replaced.body().path("recoveryCodes")).hasSize(10);
        IdentityStack.CLOCK.advance(Duration.ofSeconds(60));
        IdentityStack.awaitDirectory();
        var first = stack.signIn(null, member.email(), PASSWORD);
        assertThat(stack.post(
                                "/sessions/factor",
                                body("challenge", first.text("challenge"), "code", Factor.code(member.secret())))
                        .code())
                .isEqualTo("CODE_REFUSED");
    }

    @Test
    void aWrongCodeAtAcceptanceIsCountedAndWritesNoAuditRow() {
        String address = email();
        assertThat(invite(inviter(), address).status()).isEqualTo(200);
        Prepared prepared = prepare(address, 0);
        String wrong = "000000".equals(prepared.code()) ? "000001" : "000000";
        try (var limited = IdentityStack.start(1, "--ebenyra.identity.limits.source-failures=5")) {
            long audit = count("SELECT count(*) FROM auth_audit");
            String source = source();
            for (int i = 0; i < 8; i++) {
                var answer = IdentityStack.call(
                        limited,
                        IdentityStack.EDGE,
                        "POST",
                        "/invitations/acceptance",
                        body("token", prepared.token(), "password", PASSWORD, "code", wrong, "source", source));
                assertThat(answer.code()).isEqualTo(i < 5 ? "CODE_REFUSED" : "TRY_LATER");
            }
            assertThat(count("SELECT count(*) FROM auth_audit")).isEqualTo(audit);
        }
    }

    @Test
    void anInvitationWorksOnceForItsAddressWithAFactorWhileTheInviterKeepsTheAuthority() throws Exception {
        String inviter = inviter();
        String address = email();
        assertThat(invite(inviter, address).status()).isEqualTo(200);
        Prepared prepared = prepare(address, 0);
        String code = prepared.code();

        var answers = together(2, i -> accept(prepared, code));
        assertThat(answers).filteredOn(r -> r.status() == 200).hasSize(1);
        assertThat(count("SELECT count(*) FROM login_name WHERE email = ? AND verified_at IS NOT NULL", address))
                .isOne();

        // Who is staff already signs in to accept: no second subject, no replaced password.
        assertThat(invite(inviter, address).status()).isEqualTo(200);
        Prepared again = prepare(address, 1);
        assertThat(accept(again, again.code()).code()).isEqualTo("SIGN_IN_TO_ACCEPT");

        String later = email();
        assertThat(invite(inviter, later).status()).isEqualTo(200);
        Prepared late = prepare(later, 0);
        AuthorityFixture.revoke(inviterGrant);
        assertThat(accept(late, late.code()).code()).isEqualTo("TOKEN_INVALID");
        assertThat(invite(inviter, email()).code()).isEqualTo("FORBIDDEN");
        inviterGrant = AuthorityFixture.template(staffOf(inviter), org().tenant(), "a012", "BOOK", org().book());
        // Voided for good.
        assertThat(accept(late, late.code()).code()).isEqualTo("TOKEN_INVALID");
        assertThat(subjectOf(later)).isNull();

        String expired = email();
        assertThat(invite(inviter, expired).status()).isEqualTo(200);
        String token = mail(expired, "INVITED", 0).token();
        IdentityStack.CLOCK.advance(Duration.ofHours(73));
        IdentityStack.awaitDirectory();
        assertThat(stack.post("/invitations/preparation", body("token", token)).code())
                .isEqualTo("TOKEN_INVALID");
    }

    @Test
    void syntheticKeysCountInASandboxOnly() {
        Properties keys = new Properties();
        keys.setProperty("synthetic", "true");
        keys.setProperty("key.one", IdentityStack.publicKey(IdentityStack.AUTHORITY_ONE));
        keys.setProperty("key.two", IdentityStack.publicKey(IdentityStack.AUTHORITY_TWO));
        String one = sign(IdentityStack.AUTHORITY_ONE, "text");
        String two = sign(IdentityStack.AUTHORITY_TWO, "text");

        assertThat(new Ed25519AuthorityKeys(keys, false).signed("text", one, two))
                .isFalse();
        assertThat(new Ed25519AuthorityKeys(keys, true).signed("text", one, two))
                .isTrue();
    }

    @Test
    void factsAreReadInOrderByAnAuthorizedReaderOfTheSameEpoch() {
        var brand = IdentityStack.brand();
        stack.player(brand);
        stack.player(brand);
        assertThat(IdentityStack.call(stack.service, IdentityStack.EDGE, "GET", "/facts", null)
                        .status())
                .isEqualTo(403);
        var page = IdentityStack.call(stack.service, IdentityStack.READER, "GET", "/facts", null);
        assertThat(page.status()).as(page.body().toString()).isEqualTo(200);
        long epoch = page.body().path("epoch").asLong();
        assertThat(page.body().path("facts")).isNotEmpty();
        long first = page.body().path("facts").get(0).path("position").asLong();
        var next = IdentityStack.call(
                stack.service, IdentityStack.READER, "GET", "/facts?epoch=" + epoch + "&after=" + first, null);
        assertThat(next.body().path("facts").get(0).path("position").asLong()).isGreaterThan(first);
        assertThat(IdentityStack.call(
                                stack.service,
                                IdentityStack.READER,
                                "GET",
                                "/facts?epoch=" + (epoch + 1) + "&after=" + first,
                                null)
                        .code())
                .isEqualTo("POSITION_EXPIRED");

        // The head itself is an empty page; beyond it, in the same epoch, the reader is told.
        long head = count("SELECT fact_position FROM identity_head");
        var caughtUp = IdentityStack.call(
                stack.service, IdentityStack.READER, "GET", "/facts?epoch=" + epoch + "&after=" + head, null);
        assertThat(caughtUp.status()).isEqualTo(200);
        assertThat(caughtUp.body().path("facts")).isEmpty();
        assertThat(IdentityStack.call(
                                stack.service,
                                IdentityStack.READER,
                                "GET",
                                "/facts?epoch=" + epoch + "&after=" + (head + 1),
                                null)
                        .code())
                .isEqualTo("POSITION_AHEAD");
    }

    private static byte[] decode(String text) {
        byte[] bytes = new byte[text.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int at = 0;
        for (char letter : text.toCharArray()) {
            buffer = (buffer << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(letter);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                bytes[at++] = (byte) (buffer >>> bits);
            }
        }
        return bytes;
    }
}
