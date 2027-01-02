package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.Factor.together;
import static com.ebenyra.identitye2e.IdentityStack.body;
import static com.ebenyra.identitye2e.IdentityStack.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.identitye2e.AuthorityFixture.Org;
import com.ebenyra.identitye2e.AuthorityFixture.Staff;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The commands of administration (T303, T309, T310, T311, T311a): two people, limits, administrators and recovery. */
class AdministrationIT {

    private static final String PLATFORM_ADMINISTRATOR = "a001";

    private final IdentityStack stack = IdentityStack.shared();
    private final List<UUID> platformGrants = new ArrayList<>();

    /** Other tests count the administrators of the platform. */
    @AfterEach
    void revokeThePlatformGrants() {
        platformGrants.forEach(AuthorityFixture::revoke);
        platformGrants.clear();
    }

    private Staff platform() {
        Staff staff = AuthorityFixture.staff();
        platformGrants.add(AuthorityFixture.template(staff, null, PLATFORM_ADMINISTRATOR, "PLATFORM", null));
        return staff;
    }

    /** A tenant whose book was never activated, so that it carries no mark yet. */
    private static Org draft() {
        Org org = new Org(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        AuthorityFixture.tenant(org.tenant(), "ACTIVE");
        AuthorityFixture.book(org.tenant(), org.book(), org.operator(), "DRAFT");
        IdentityStack.awaitDirectory();
        return org;
    }

    private IdentityStack.Response send(Staff staff, String path, Map<String, Object> command) {
        Map<String, Object> all = new LinkedHashMap<>(command);
        all.put("handle", staff.handle());
        return stack.post(path, all);
    }

    private IdentityStack.Response decide(Staff staff, IdentityStack.Response pending) {
        assertThat(pending.text("status")).as(pending.body().toString()).isEqualTo("PENDING");
        return send(staff, "/changes/" + pending.text("changeId") + "/decision", body("approve", true));
    }

    private static void applied(IdentityStack.Response response) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        assertThat(response.text("status")).as(response.body().toString()).isEqualTo("APPLIED");
    }

    private static Map<String, Object> spec(String template, String scope, UUID scopeId) {
        return body("role", AuthorityFixture.role(template), "scope", scope, "scopeId", scopeId);
    }

    private IdentityStack.Response grant(Staff giver, Org org, Staff receiver, Map<String, Object> spec) {
        return send(giver, "/grants", body("tenantId", org.tenant(), "subjectId", receiver.subject(), "grant", spec));
    }

    private static int administrators(Org org) {
        return Math.toIntExact(count(
                "SELECT count(DISTINCT g.subject_id) FROM access_grant g JOIN subject s ON s.id = g.subject_id "
                        + "WHERE g.tenant_id = ? AND g.revoked_at IS NULL AND g.confirmed AND s.state = 'ACTIVE' "
                        + "AND g.role_id = ? AND NOT EXISTS (SELECT 1 FROM restriction r WHERE r.subject_id = "
                        + "g.subject_id AND r.tenant_id = g.tenant_id AND r.kind = 'TENANT' AND r.lifted_at IS NULL)",
                org.tenant(),
                AuthorityFixture.role("a010")));
    }

    private static KeyPair key() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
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

    private void registerKey(Staff first, Staff second, Org org, KeyPair pair) {
        String publicKey = IdentityStack.publicKey(pair);
        String fingerprint = TenancyStack.sha(publicKey);
        String challenge = "ebenyra-tenant-recovery-key/1\nenvironment=test\ndeployment=e2e\ntenant=" + org.tenant()
                + "\nfingerprint=" + fingerprint;
        applied(decide(
                second,
                send(
                        first,
                        "/tenants/" + org.tenant() + "/recovery-key",
                        body(
                                "publicKey",
                                publicKey,
                                "fingerprint",
                                fingerprint,
                                "holderOne",
                                "Synthetic Holder One",
                                "holderTwo",
                                "Synthetic Holder Two",
                                "possession",
                                sign(pair, challenge)))));
    }

    /** Two usable Tenant Administrators, made by the owner of the database, and the mark. */
    private record Tenant(Org org, Staff one, Staff two, UUID grantOne, UUID grantTwo) {}

    private static Tenant tenant() {
        Org org = AuthorityFixture.org();
        Staff one = AuthorityFixture.staff();
        Staff two = AuthorityFixture.staff();
        return new Tenant(
                org,
                one,
                two,
                AuthorityFixture.template(one, org.tenant(), "a010", "TENANT", null),
                AuthorityFixture.template(two, org.tenant(), "a010", "TENANT", null));
    }

    @Test
    void thePlatformAppointsTheFirstAdministratorsAndASecondNeedsARegisteredKey() {
        Org org = draft();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        Staff first = AuthorityFixture.staff();
        Staff second = AuthorityFixture.staff();

        var pending = grant(platformOne, org, first, spec("a010", "TENANT", null));
        assertThat(decide(platformOne, pending).code()).isEqualTo("FORBIDDEN");
        assertThat(decide(first, pending).code()).isEqualTo("FORBIDDEN");
        applied(decide(platformTwo, pending));

        // The tenant has an eligible approver now, so the platform no longer stands in.
        var next = grant(platformOne, org, second, spec("a010", "TENANT", null));
        assertThat(decide(platformTwo, next).code()).isEqualTo("FORBIDDEN");
        assertThat(decide(first, next).code()).isEqualTo("RECOVERY_KEY_REQUIRED");
        assertThat(administrators(org)).isOne();

        registerKey(platformOne, platformTwo, org, key());
        applied(decide(first, next));
        assertThat(administrators(org)).isEqualTo(2);
        assertThat(count(
                        "SELECT count(*) FROM tenant_access WHERE tenant_id = ? AND marked_at IS NOT NULL",
                        org.tenant()))
                .isOne();
        // "The first administrators" works only before the mark.
        assertThat(grant(platformOne, org, AuthorityFixture.staff(), spec("a010", "TENANT", null))
                        .code())
                .isEqualTo("FORBIDDEN");
    }

    @Test
    void nobodyGivesMoreThanTheyHoldAndNobodyDecidesTheirOwn() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff bookAdministrator = AuthorityFixture.staff();
        AuthorityFixture.template(bookAdministrator, org.tenant(), "a012", "BOOK", org.book());
        Staff receiver = AuthorityFixture.staff();

        assertThat(grant(bookAdministrator, org, receiver, spec("a014", "ALL_BOOKS", null))
                        .code())
                .isEqualTo("FORBIDDEN");
        assertThat(grant(bookAdministrator, org, receiver, spec("a010", "TENANT", null))
                        .code())
                .isEqualTo("FORBIDDEN");
        assertThat(grant(bookAdministrator, org, bookAdministrator, spec("a014", "BOOK", org.book()))
                        .code())
                .isEqualTo("FORBIDDEN");
        applied(grant(bookAdministrator, org, receiver, spec("a014", "BOOK", org.book())));

        var wide = grant(tenant.one(), org, receiver, spec("a014", "ALL_BOOKS", null));
        assertThat(decide(tenant.one(), wide).code()).isEqualTo("FORBIDDEN");
        assertThat(decide(receiver, wide).code()).isEqualTo("FORBIDDEN");
        applied(decide(tenant.two(), wide));

        // An auditor writes nothing in the tenant: the pair is refused when it is given.
        var auditor = grant(tenant.one(), org, receiver, spec("a020", "TENANT", null));
        assertThat(
                        auditor.text("status").equals("PENDING")
                                ? decide(tenant.two(), auditor).code()
                                : auditor.code())
                .isEqualTo("INCOMPATIBLE_GRANT");
    }

    /** A-STF-08: removals at once, by different paths, never leave fewer than two by the act of one person. */
    @Test
    void concurrentRemovalsNeverLeaveFewerThanTwoAdministrators() throws Exception {
        for (int round = 0; round < 4; round++) {
            Tenant tenant = tenant();
            Org org = tenant.org();
            Staff three = AuthorityFixture.staff();
            UUID grantThree = AuthorityFixture.template(three, org.tenant(), "a010", "TENANT", null);
            Staff platform = platform();

            var answers = together(3, i -> switch (i) {
                case 0 ->
                    send(tenant.one(), "/grants/" + tenant.grantTwo() + "/revocation", body("tenantId", org.tenant()));
                case 1 ->
                    send(
                            tenant.two(),
                            "/restrictions",
                            body("tenantId", org.tenant(), "subjectId", three.subject(), "kind", "TENANT"));
                default -> round(platform, tenant.one());
            });

            assertThat(answers)
                    .allSatisfy(answer -> assertThat(answer.status())
                            .as(answer.body().toString())
                            .isIn(200, 403));
            assertThat(administrators(org)).as("round " + round).isGreaterThanOrEqualTo(2);
            assertThat(answers)
                    .filteredOn(answer -> answer.text("status").equals("APPLIED"))
                    .as(answers.toString())
                    .hasSize(1);
            assertThat(grantThree).isNotNull();
            revokeThePlatformGrants();
        }
    }

    private IdentityStack.Response round(Staff platform, Staff target) {
        return send(platform, "/staff-subjects/" + target.subject() + "/disable", body());
    }

    @Test
    void aLockIsNeverRefusedAndALoneAdministratorCannotRemoveTheOther() {
        Tenant tenant = tenant();
        Org org = tenant.org();

        var revoked =
                send(tenant.one(), "/grants/" + tenant.grantTwo() + "/revocation", body("tenantId", org.tenant()));
        assertThat(revoked.text("status")).as(revoked.body().toString()).isEqualTo("PENDING");
        assertThat(administrators(org)).isEqualTo(2);

        applied(send(platform(), "/staff-subjects/" + tenant.two().subject() + "/lock", body()));
        assertThat(administrators(org)).isOne();
        // The last one is not removed at all.
        assertThat(send(tenant.one(), "/grants/" + tenant.grantOne() + "/revocation", body("tenantId", org.tenant()))
                        .status())
                .isEqualTo(403);
    }

    @Test
    void aShiftLeadRestrictsAloneLiftingTakesTwoAndAFourthPersonInAnHourIsRefused() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff lead = AuthorityFixture.staff();
        AuthorityFixture.template(lead, org.tenant(), "a013", "BOOK", org.book());
        List<Staff> traders = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Staff trader = AuthorityFixture.staff();
            AuthorityFixture.template(trader, org.tenant(), "a014", "ALL_BOOKS", null);
            traders.add(trader);
        }
        AuthorityFixture.expect(AuthorityFixture.change(stack, traders.get(0), org, "trading:instruct"), 200, "");

        String restriction = null;
        for (int i = 0; i < 4; i++) {
            var answer = send(
                    lead,
                    "/restrictions",
                    body(
                            "tenantId", org.tenant(),
                            "subjectId", traders.get(i).subject(),
                            "kind", "BOOK",
                            "bookId", org.book()));
            if (i < 3) {
                applied(answer);
                restriction = restriction == null ? answer.text("restrictionId") : restriction;
            } else {
                assertThat(answer.status()).as(answer.body().toString()).isEqualTo(403);
            }
        }
        assertThat(AuthorityFixture.change(stack, traders.get(0), org, "trading:instruct")
                        .status())
                .isEqualTo(403);

        var lift = send(tenant.one(), "/restrictions/" + restriction + "/lifting", body("tenantId", org.tenant()));
        assertThat(decide(tenant.one(), lift).code()).isEqualTo("FORBIDDEN");
        applied(decide(tenant.two(), lift));
        AuthorityFixture.expect(AuthorityFixture.change(stack, traders.get(0), org, "trading:instruct"), 200, "");
    }

    @Test
    void anUnlockReplacesTheMethodsAndTheGrantsWaitForTheTenant() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        Staff trader = AuthorityFixture.staff();
        UUID grant = AuthorityFixture.template(trader, org.tenant(), "a014", "ALL_BOOKS", null);

        applied(send(platformOne, "/staff-subjects/" + trader.subject() + "/lock", body()));
        var unlock = send(platformOne, "/staff-subjects/" + trader.subject() + "/unlock", body());
        assertThat(decide(platformOne, unlock).code()).isEqualTo("FORBIDDEN");
        var decided = decide(platformTwo, unlock);
        applied(decided);
        String code = decided.text("enrolmentCode");
        assertThat(code).isNotEmpty();
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND NOT confirmed", grant))
                .isOne();

        var prepared = stack.post("/invitations/preparation", body("token", code));
        assertThat(prepared.status()).as(prepared.body().toString()).isEqualTo(200);
        var accepted = stack.post(
                "/invitations/acceptance",
                body(
                        "token",
                        code,
                        "password",
                        IdentityStack.PASSWORD,
                        "code",
                        Factor.code(Factor.decode(prepared.text("secret")))));
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", trader.subject()))
                .isEqualTo("ACTIVE");

        var confirm = send(tenant.one(), "/grants/" + grant + "/confirmation", body("tenantId", org.tenant()));
        applied(decide(tenant.two(), confirm));
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND confirmed", grant))
                .isOne();
    }

    private static String statement(Org org, String purpose, Duration life, long epoch, UUID id, Staff... appointees) {
        StringBuilder text = new StringBuilder("purpose=" + purpose + "\nenvironment=test\ndeployment=e2e\ntenant="
                + org.tenant() + "\nepoch=" + epoch + "\nid=" + id + "\nexpires="
                + IdentityStack.CLOCK.instant().plus(life));
        for (Staff appointee : appointees) {
            text.append("\nappointee=")
                    .append(IdentityStack.value(
                            "SELECT email FROM login_name WHERE subject_id = ?", appointee.subject()))
                    .append('|')
                    .append(appointee.subject());
        }
        return text.toString();
    }

    private IdentityStack.Response appoint(Staff staff, Org org, String text, KeyPair pair) {
        return send(
                staff,
                "/tenants/" + org.tenant() + "/appointments",
                body("statement", text, "signature", sign(pair, text)));
    }

    @Test
    void recoveryNeedsTwoRecoveryAdministratorsAndAStatementOfTheTenant() {
        Org org = AuthorityFixture.org();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        KeyPair pair = key();
        registerKey(platformOne, platformTwo, org, pair);
        Staff recoveryOne = AuthorityFixture.staff();
        Staff recoveryTwo = AuthorityFixture.staff();
        Staff first = AuthorityFixture.staff();
        Staff second = AuthorityFixture.staff();
        Map<String, Object> opening = body(
                "first",
                recoveryOne.subject(),
                "second",
                recoveryTwo.subject(),
                "hours",
                24,
                "reason",
                "synthetic incident");
        String path = "/tenants/" + org.tenant() + "/recovery-administrators";

        applied(decide(platformTwo, send(platformOne, path, opening)));
        // They appoint and nothing else.
        assertThat(grant(recoveryOne, org, first, spec("a014", "BOOK", org.book()))
                        .status())
                .isEqualTo(403);

        long epoch = count("SELECT epoch FROM security_epoch");
        String restore = "RESTORE_TENANT_ADMINISTRATION";
        String good = statement(org, restore, Duration.ofHours(1), epoch, UUID.randomUUID(), first, second);
        for (String bad : new String[] {
            statement(org, "ATTEST_AFTER_RESTORE", Duration.ofHours(1), epoch, UUID.randomUUID(), first),
            statement(org, restore, Duration.ofHours(25), epoch, UUID.randomUUID(), first),
            statement(org, restore, Duration.ofHours(-1), epoch, UUID.randomUUID(), first),
            statement(org, restore, Duration.ofHours(1), epoch + 1, UUID.randomUUID(), first),
            statement(draft(), restore, Duration.ofHours(1), epoch, UUID.randomUUID(), first)
        }) {
            assertThat(appoint(recoveryOne, org, bad, pair).status()).as(bad).isEqualTo(403);
        }
        assertThat(appoint(recoveryOne, org, good, key()).status()).isEqualTo(403);
        assertThat(appoint(platformOne, org, good, pair).status()).isEqualTo(403);

        var pending = appoint(recoveryOne, org, good, pair);
        assertThat(decide(recoveryOne, pending).code()).isEqualTo("FORBIDDEN");
        applied(decide(recoveryTwo, pending));
        assertThat(administrators(org)).isEqualTo(2);
        assertThat(count(
                        "SELECT count(*) FROM access_grant WHERE tenant_id = ? AND role_id = ? AND revoked_at IS NULL",
                        org.tenant(),
                        AuthorityFixture.role("a0f0")))
                .isZero();
        // With two usable ones recovery is refused.
        assertThat(send(platformOne, path, opening).code()).isEqualTo("ADMINISTRATORS_EXIST");

        // A used statement is not used again.
        IdentityStack.asOwner("UPDATE access_grant SET revoked_at = now() WHERE tenant_id = '" + org.tenant()
                + "' AND revoked_at IS NULL");
        applied(decide(platformTwo, send(platformOne, path, opening)));
        var replay = appoint(recoveryOne, org, good, pair);
        assertThat(decide(recoveryTwo, replay).code()).isEqualTo("STATEMENT_USED");
    }

    @Test
    void aRoleVersionChangesNoGrantAndAWithdrawnOneGivesNothing() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        var written = send(
                tenant.one(),
                "/roles",
                body(
                        "tenantId", org.tenant(),
                        "name", "synthetic protector",
                        "usable", List.of("trading:protect", "board:withdraw"),
                        "delegable", List.of()));
        var decided = decide(tenant.two(), written);
        applied(decided);
        UUID role = UUID.fromString(decided.text("roleId"));
        Staff holder = AuthorityFixture.staff();
        applied(grant(tenant.one(), org, holder, body("role", role, "scope", "BOOK", "scopeId", org.book())));
        AuthorityFixture.expect(AuthorityFixture.change(stack, holder, org, "board:withdraw"), 200, "");

        applied(send(tenant.one(), "/roles/" + role + "/withdrawal", body("tenantId", org.tenant())));

        assertThat(AuthorityFixture.change(stack, holder, org, "board:withdraw").status())
                .isNotEqualTo(200);
    }

    /** M2 of the review of slice (a), as the runtime role. */
    @Test
    void theDatabaseHoldsAGrantToItsTenantAndSealsAPublishedVersion() {
        Tenant tenant = tenant();
        Org other = AuthorityFixture.org();
        Staff staff = AuthorityFixture.staff();
        UUID role = UUID.randomUUID();
        IdentityStack.asOwner(
                "INSERT INTO access_role (id, tenant_id, name) VALUES ('" + role + "', '"
                        + tenant.org().tenant() + "', 'synthetic')",
                "INSERT INTO role_version (role_id, version, created_at) VALUES ('" + role + "', 1, now())",
                "INSERT INTO tenant_access VALUES ('" + other.tenant() + "', 1) ON CONFLICT DO NOTHING");
        assertThatThrownBy(() -> IdentityStack.as("app", insertGrant(staff, other.tenant(), role, "TENANT")))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("published");
        IdentityStack.asOwner("UPDATE role_version SET published_at = now() WHERE role_id = '" + role + "'");
        for (UUID elsewhere : new UUID[] {other.tenant(), null}) {
            assertThatThrownBy(() -> IdentityStack.as(
                            "app", insertGrant(staff, elsewhere, role, elsewhere == null ? "PLATFORM" : "TENANT")))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("another tenant");
        }
        assertThatThrownBy(() -> IdentityStack.as(
                        "app", insertGrant(staff, tenant.org().tenant(), AuthorityFixture.role("a001"), "TENANT")))
                .hasMessageContaining("scope");
        for (UUID sealed : new UUID[] {role, AuthorityFixture.role("a014")}) {
            assertThatThrownBy(() -> IdentityStack.as(
                            "app",
                            "INSERT INTO role_permission VALUES ('" + sealed
                                    + "', 1, 'identity:grant.write', true, true)"))
                    .hasMessageContaining("published");
        }
    }

    private static String insertGrant(Staff staff, UUID tenant, UUID role, String scope) {
        return "INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, scope_kind, created_at, "
                + "confirmed, attested_epoch) VALUES ('" + UUID.randomUUID() + "', '" + staff.subject() + "', "
                + (tenant == null ? "NULL" : "'" + tenant + "'") + ", '" + role + "', 1, '" + scope
                + "', now(), true, 1)";
    }

    /** M1 of the review: an unconfirmed book is UNKNOWN, and only taking away works in it. */
    @Test
    void anUnconfirmedBookIsUnknownAndOnlyProtectionWorks() {
        Org org = AuthorityFixture.org();
        Staff trader = AuthorityFixture.staff();
        AuthorityFixture.template(trader, org.tenant(), "a014", "BOOK", org.book());
        AuthorityFixture.expect(AuthorityFixture.change(stack, trader, org, "trading:instruct"), 200, "");
        String actor = IdentityStack.value(
                "SELECT actor_ref FROM actor_ref WHERE tenant_id = ? AND subject_id = ?",
                org.tenant(),
                trader.subject());
        // The record as S01 emits it for a book that nobody confirmed since the epoch changed.
        IdentityStack.DIRECTORY.put(
                "BOOK",
                org.book(),
                Map.of(
                        "tenantId",
                        org.tenant().toString(),
                        "operatorId",
                        org.operator().toString(),
                        "realmId",
                        UUID.randomUUID().toString(),
                        "state",
                        "ACTIVE",
                        "usableState",
                        "SUSPENDED",
                        "confirmed",
                        "false"));
        IdentityStack.awaitDirectory();

        var standing = IdentityStack.call(
                stack.service,
                IdentityStack.TRADING,
                "POST",
                "/standing-authority",
                body(
                        "scopeKind", "BOOK",
                        "tenantId", org.tenant(),
                        "bookId", org.book(),
                        "subject", actor,
                        "permissions", List.of("trading:instruct")));

        assertThat(standing.text("status")).as(standing.body().toString()).isEqualTo("UNKNOWN");
        AuthorityFixture.expect(AuthorityFixture.change(stack, trader, org, "board:withdraw"), 200, "");
        assertThat(AuthorityFixture.read(stack, trader, org, "trading:read").status())
                .isEqualTo(403);
    }

    @Test
    void theSecurityChainAndTheFeedsServeTheWitnesses() {
        Tenant tenant = tenant();
        var before = get("/security-chain?number=0");
        applied(send(platform(), "/staff-subjects/" + tenant.two().subject() + "/lock", body()));

        var chain = get("/security-chain?number=" + before.body().path("number").asLong());

        assertThat(chain.body().path("number").asLong())
                .isGreaterThan(before.body().path("number").asLong());
        assertThat(chain.text("digestAt")).isEqualTo(before.text("digest"));
        assertThat(get("/security-chain?number=999999999").text("digestAt")).isEmpty();
        var facts = get("/staff-security-facts");
        assertThat(facts.body().toString())
                .contains(tenant.two().subject().toString(), "SubjectLocked")
                .doesNotContain("synthetic.test");
        assertThat(get("/tenant-recovery").status()).isEqualTo(200);
        assertThat(IdentityStack.call(stack.service, IdentityStack.EDGE, "GET", "/security-chain", null)
                        .status())
                .isEqualTo(403);
    }

    private IdentityStack.Response get(String path) {
        return IdentityStack.call(stack.service, IdentityStack.WITNESS, "GET", path, null);
    }
}
