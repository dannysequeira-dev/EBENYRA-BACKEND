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
        String change = pending.text("changeId");
        // The decision states the scope of the change, as the edge binds it.
        UUID tenant = stack.tenantOfChange(change);
        return send(
                staff,
                "/changes/" + change + "/decision",
                tenant == null ? body("approve", true) : body("approve", true, "tenantId", tenant.toString()));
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

    /** Platform policy and the reactivation of a tenant take a requester and an approver (ADR-032). */
    @Test
    void theAdministratorOfThePlatformGivesThePolicyAuthorAndTheApproverRoles() {
        Staff platformOne = platform();
        Staff platformTwo = platform();
        for (String template : List.of("a003", "a004")) {
            Staff receiver = AuthorityFixture.staff();
            var pending = send(
                    platformOne,
                    "/grants",
                    body("tenantId", null, "subjectId", receiver.subject(), "grant", spec(template, "PLATFORM", null)));
            applied(decide(platformTwo, pending));
            platformGrants.add(UUID.fromString(IdentityStack.value(
                    "SELECT id::text FROM access_grant WHERE subject_id = ? AND revoked_at IS NULL",
                    receiver.subject())));
        }
    }

    /** After a restore, a key that S01 saw replaced is behind: only the one it saw can be registered again. */
    @Test
    void afterARestoreOnlyTheWitnessedRecoveryKeyCanBeRegisteredAgain() {
        Org org = draft();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        registerKey(platformOne, platformTwo, org, key());
        KeyPair seen = key();
        IdentityStack.asOwner("INSERT INTO recovery_key_witness VALUES ('" + org.tenant() + "', 3, '"
                + TenancyStack.sha(IdentityStack.publicKey(seen)) + "')");

        assertThatThrownBy(() -> registerKey(platformOne, platformTwo, org, key()))
                .hasMessageContaining("KEY_NOT_WITNESSED");
        registerKey(platformOne, platformTwo, org, seen);

        assertThat(count("SELECT max(version) FROM tenant_recovery_key WHERE tenant_id = ?", org.tenant()))
                .isEqualTo(3);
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
        // A decision that states another scope than the change has, or none, does not see it.
        String decision = "/changes/" + lift.text("changeId") + "/decision";
        assertThat(send(
                                tenant.two(),
                                decision,
                                body(
                                        "approve",
                                        true,
                                        "tenantId",
                                        UUID.randomUUID().toString()))
                        .code())
                .isEqualTo("NOT_FOUND");
        assertThat(send(tenant.two(), decision, body("approve", true)).code()).isEqualTo("NOT_FOUND");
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
        String handover = decided.text("handoverCode");
        // M1: neither person of the reset sees the code; it goes to the address of the subject.
        String code = invitationCode(trader, 1);
        assertThat(handover).isNotBlank().isNotEqualTo(code);
        assertThat(decided.body().toString()).doesNotContain(code);
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND NOT confirmed", grant))
                .isOne();

        // A-STF-17: neither the mailbox alone nor the approver alone enrols anything.
        assertThat(enrol(code).code()).isEqualTo("TOKEN_INVALID");
        assertThat(enrol(code, "a-guessed-handover-code").code()).isEqualTo("TOKEN_INVALID");
        assertThat(enrol(handover).code()).isEqualTo("TOKEN_INVALID");
        assertThat(enrol(handover, handover).code()).isEqualTo("TOKEN_INVALID");
        assertThat(state(trader)).isEqualTo("LOCKED");

        var accepted = enrol(code, handover);
        assertThat(accepted.status()).as(accepted.body().toString()).isEqualTo(200);
        assertThat(IdentityStack.value("SELECT state FROM subject WHERE id = ?", trader.subject()))
                .isEqualTo("ACTIVE");
        assertThat(count("SELECT count(*) FROM access_grant WHERE id = ? AND NOT confirmed", grant))
                .isOne();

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
        UUID other = AuthorityFixture.staff().subject();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        applied(send(platformOne, "/staff-subjects/" + other + "/disable", body()));
        applied(decide(platformTwo, send(platformOne, "/staff-subjects/" + other + "/enable", body())));

        var facts = get("/staff-security-facts");
        assertThat(facts.body().toString()).contains("SubjectEnabled");
        assertThat(facts.body().toString())
                .contains(tenant.two().subject().toString(), "SubjectLocked")
                .doesNotContain("synthetic.test");
        assertThat(get("/tenant-recovery").status()).isEqualTo(200);
        assertThat(IdentityStack.call(stack.service, IdentityStack.EDGE, "GET", "/security-chain", null)
                        .status())
                .isEqualTo(403);
    }

    private static String email(Staff staff) {
        return IdentityStack.value("SELECT email FROM login_name WHERE subject_id = ?", staff.subject());
    }

    /** The token of the n-th invitation mailed to the address, waited for. */
    private static String mailed(String address, int nth) {
        for (int i = 0; i < 100; i++) {
            var found = IdentityStack.MAILBOX.stream()
                    .filter(mail -> mail.recipient().equals(address) && "INVITED".equals(mail.kind()))
                    .toList();
            if (found.size() >= nth) {
                return found.get(nth - 1).token();
            }
            IdentityStack.pause(100);
        }
        throw new IllegalStateException("No invitation was mailed");
    }

    private static String invitationCode(Staff staff, int nth) {
        return mailed(email(staff), nth);
    }

    private IdentityStack.Response enrol(String token) {
        return enrol(token, null);
    }

    private IdentityStack.Response enrol(String token, String handover) {
        var prepared = stack.post("/invitations/preparation", body("token", token, "handoverCode", handover));
        if (prepared.status() != 200) {
            return prepared;
        }
        return stack.post(
                "/invitations/acceptance",
                body(
                        "token",
                        token,
                        "password",
                        IdentityStack.PASSWORD,
                        "code",
                        Factor.code(Factor.decode(prepared.text("secret"))),
                        "handoverCode",
                        handover));
    }

    private IdentityStack.Response onStaff(Staff actor, Staff subject, String action) {
        return send(actor, "/staff-subjects/" + subject.subject() + "/" + action, body());
    }

    private static boolean confirmed(UUID grant) {
        return count("SELECT count(*) FROM access_grant WHERE id = ? AND confirmed", grant) == 1;
    }

    private static String state(Staff staff) {
        return IdentityStack.value("SELECT state FROM subject WHERE id = ?", staff.subject());
    }

    /** H1: nobody gets authority by their own invitation or approval. */
    @Test
    void nobodyInvitesOrApprovesTheirOwnAddress() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        var spec = spec("a014", "ALL_BOOKS", null);
        assertThat(send(
                                tenant.one(),
                                "/invitations",
                                body("tenantId", org.tenant(), "email", email(tenant.one()), "grants", List.of(spec)))
                        .code())
                .isEqualTo("FORBIDDEN");
        var pending = send(
                tenant.one(),
                "/invitations",
                body("tenantId", org.tenant(), "email", email(tenant.two()), "grants", List.of(spec)));
        assertThat(decide(tenant.two(), pending).code()).isEqualTo("FORBIDDEN");
        assertThatThrownBy(() -> IdentityStack.as(
                        "app",
                        "INSERT INTO invitation (id, token_digest, tenant_id, email, grants, inviter_id, bootstrap, "
                                + "created_at, expires_at, epoch, accepted_at, subject_id) VALUES ('"
                                + UUID.randomUUID() + "', '" + "d".repeat(64) + "', NULL, 'x@synthetic.test', '-', '"
                                + tenant.one().subject() + "', false, now(), now(), 1, now(), '"
                                + tenant.one().subject() + "')"))
                .hasMessageContaining("invitation_not_own");
    }

    /** T311a: the approver is judged again at the acceptance. */
    @Test
    void anApproverThatLostAuthorityVoidsTheInvitation() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        String address = "invited-" + UUID.randomUUID() + "@synthetic.test";
        var pending = send(
                tenant.one(),
                "/invitations",
                body("tenantId", org.tenant(), "email", address, "grants", List.of(spec("a014", "ALL_BOOKS", null))));
        applied(decide(tenant.two(), pending));
        String token = mailed(address, 1);

        AuthorityFixture.revoke(tenant.grantTwo());

        assertThat(enrol(token).code()).isEqualTo("TOKEN_INVALID");
        assertThat(count("SELECT count(*) FROM login_name WHERE email = ?", address))
                .isZero();
    }

    /** H2: a code of an earlier reset works no longer after any later act on the subject. */
    @Test
    void anOlderEnrolmentCodeIsVoid() {
        Staff platformOne = platform();
        Staff platformTwo = platform();
        Staff person = AuthorityFixture.staff();
        applied(onStaff(platformOne, person, "lock"));
        var one = decide(platformTwo, onStaff(platformOne, person, "unlock"));
        applied(one);
        String first = invitationCode(person, 1);
        var two = decide(platformTwo, onStaff(platformOne, person, "unlock"));
        applied(two);
        String second = invitationCode(person, 2);

        assertThat(enrol(first, one.text("handoverCode")).code()).isEqualTo("TOKEN_INVALID");
        applied(onStaff(platformOne, person, "disable"));
        assertThat(enrol(second, two.text("handoverCode")).code()).isEqualTo("TOKEN_INVALID");
        applied(decide(platformTwo, onStaff(platformOne, person, "enable")));
        assertThat(enrol(second, two.text("handoverCode")).code()).isEqualTo("TOKEN_INVALID");
        assertThat(state(person)).isEqualTo("ACTIVE");
    }

    /** M2: an enabled person holds nothing until the tenant confirms it. */
    @Test
    void enablingLeavesEveryGrantToItsTenant() {
        Tenant tenant = tenant();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        Staff trader = AuthorityFixture.staff();
        UUID grant = AuthorityFixture.template(trader, tenant.org().tenant(), "a014", "ALL_BOOKS", null);
        applied(onStaff(platformOne, trader, "disable"));

        applied(decide(platformTwo, onStaff(platformOne, trader, "enable")));

        assertThat(confirmed(grant)).isFalse();
    }

    /** M1: neither person of a reset confirms anything of the subject, also as an administrator of the tenant. */
    @Test
    void thePeopleOfAResetConfirmNothing() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        platformGrants.add(AuthorityFixture.template(tenant.one(), null, PLATFORM_ADMINISTRATOR, "PLATFORM", null));
        Staff platformTwo = platform();
        Staff trader = AuthorityFixture.staff();
        UUID grant = AuthorityFixture.template(trader, org.tenant(), "a014", "ALL_BOOKS", null);
        applied(decide(platformTwo, onStaff(tenant.one(), trader, "factor-reset")));
        applied(onStaff(platformTwo, trader, "disable"));
        applied(decide(platform(), onStaff(platformTwo, trader, "enable")));
        String path = "/grants/" + grant + "/confirmation";

        assertThat(send(tenant.one(), path, body("tenantId", org.tenant())).code())
                .isEqualTo("FORBIDDEN");
        var pending = send(tenant.two(), path, body("tenantId", org.tenant()));
        assertThat(decide(tenant.one(), pending).code()).isEqualTo("FORBIDDEN");
    }

    private UUID role(Tenant tenant, UUID existing, String... usable) {
        var written = send(
                tenant.one(),
                "/roles",
                body(
                        "tenantId", tenant.org().tenant(),
                        "roleId", existing,
                        "name", "synthetic",
                        "usable", List.of(usable),
                        "delegable", List.of()));
        var decided = decide(tenant.two(), written);
        applied(decided);
        return UUID.fromString(decided.text("roleId"));
    }

    /** M3: a confirmation is judged by the version that the grant holds. */
    @Test
    void aConfirmationJudgesTheHeldVersion() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        UUID role = role(tenant, null, "identity:restriction.lift");
        Staff holder = AuthorityFixture.staff();
        var given = grant(tenant.one(), org, holder, body("role", role, "scope", "BOOK", "scopeId", org.book()));
        applied(decide(tenant.two(), given));
        role(tenant, role, "board:withdraw");
        UUID grant = UUID.fromString(
                IdentityStack.value("SELECT id FROM access_grant WHERE subject_id = ?", holder.subject()));
        IdentityStack.asOwner("UPDATE access_grant SET confirmed = false WHERE id = '" + grant + "'");

        var confirm = send(tenant.one(), "/grants/" + grant + "/confirmation", body("tenantId", org.tenant()));

        assertThat(confirm.text("status")).as(confirm.body().toString()).isEqualTo("PENDING");
    }

    /** M4. */
    @Test
    void aRestrictionOnAnAdministratorOfAMarkedTenantIsLifted() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff three = AuthorityFixture.staff();
        AuthorityFixture.template(three, org.tenant(), "a010", "TENANT", null);
        var restricted = send(
                tenant.one(),
                "/restrictions",
                body("tenantId", org.tenant(), "subjectId", three.subject(), "kind", "TENANT"));
        applied(restricted);

        var lift = send(
                tenant.one(),
                "/restrictions/" + restricted.text("restrictionId") + "/lifting",
                body("tenantId", org.tenant()));
        applied(decide(tenant.two(), lift));

        assertThat(count(
                        "SELECT count(*) FROM restriction WHERE subject_id = ? AND lifted_at IS NULL", three.subject()))
                .isZero();
    }

    /** M5: taking away does not wait for the directory. */
    @Test
    void containmentWorksWhileTheDirectoryCannotBeRead() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff platform = platform();
        Staff lead = AuthorityFixture.staff();
        AuthorityFixture.template(lead, org.tenant(), "a013", "ALL_BOOKS", null);
        Staff trader = AuthorityFixture.staff();
        UUID grant = AuthorityFixture.template(trader, org.tenant(), "a014", "BOOK", org.book());
        IdentityStack.DIRECTORY.down = true;
        try {
            IdentityStack.pause(6_000);
            applied(send(
                    lead,
                    "/restrictions",
                    body(
                            "tenantId", org.tenant(),
                            "subjectId", trader.subject(),
                            "kind", "BOOK",
                            "bookId", org.book())));
            applied(send(tenant.one(), "/grants/" + grant + "/revocation", body("tenantId", org.tenant())));
            applied(onStaff(platform, trader, "lock"));
        } finally {
            IdentityStack.DIRECTORY.down = false;
            IdentityStack.awaitDirectory();
        }
    }

    /** A-STF-17: what one tenant sees and does of a person who also works for another. */
    @Test
    void aTenantSeesAndTouchesNothingOfAnotherTenant() {
        Tenant a = tenant();
        Tenant b = tenant();
        Staff platformOne = platform();
        Staff platformTwo = platform();
        Staff person = AuthorityFixture.staff();
        UUID inA = AuthorityFixture.template(person, a.org().tenant(), "a014", "ALL_BOOKS", null);
        UUID inB = AuthorityFixture.template(person, b.org().tenant(), "a014", "ALL_BOOKS", null);

        for (String action : new String[] {"lock", "disable", "unlock", "enable", "factor-reset"}) {
            assertThat(onStaff(a.one(), person, action).status()).as(action).isIn(403, 409);
        }
        assertThat(send(
                                a.one(),
                                "/grants/" + inB + "/revocation",
                                body("tenantId", a.org().tenant()))
                        .status())
                .isEqualTo(404);
        assertThat(send(a.one(), "/grants/query", body("tenantId", b.org().tenant()))
                        .status())
                .isIn(403, 404);

        var listed = send(a.one(), "/grants/query", body("tenantId", a.org().tenant()));
        assertThat(listed.status()).as(listed.body().toString()).isEqualTo(200);
        assertThat(listed.body().toString())
                .contains(inA.toString(), "actorRef")
                .doesNotContain(
                        inB.toString(),
                        b.org().tenant().toString(),
                        "subjectId",
                        person.subject().toString());
        var invited = send(
                a.one(),
                "/invitations",
                body(
                        "tenantId", a.org().tenant(),
                        "email", email(person),
                        "grants", List.of(spec("a014", "BOOK", a.org().book()))));
        applied(invited);
        assertThat(invited.body().toString()).doesNotContain(person.subject().toString());

        // A reference of the tenant names the person in a command of that tenant, and nowhere else.
        String reference = IdentityStack.value(
                "SELECT actor_ref FROM actor_ref WHERE tenant_id = ? AND subject_id = ?",
                a.org().tenant(),
                person.subject());
        assertThat(send(
                                b.one(),
                                "/restrictions",
                                body("tenantId", b.org().tenant(), "actorRef", reference, "kind", "TENANT"))
                        .status())
                .isEqualTo(404);
        applied(send(
                a.one(), "/restrictions", body("tenantId", a.org().tenant(), "actorRef", reference, "kind", "TENANT")));

        var reset = decide(platformTwo, onStaff(platformOne, person, "factor-reset"));
        applied(reset);
        assertThat(confirmed(inA)).isFalse();
        assertThat(confirmed(inB)).isFalse();
        assertThat(enrol(invitationCode(person, 2), reset.text("handoverCode")).status())
                .isEqualTo(200);
        var confirm = send(
                a.one(),
                "/grants/" + inA + "/confirmation",
                body("tenantId", a.org().tenant()));
        applied(decide(a.two(), confirm));
        assertThat(confirmed(inA)).isTrue();
        assertThat(confirmed(inB)).isFalse();
    }

    /** A role of the tenant that makes a Tenant Administrator, held by a third person. */
    private static UUID administratorRole(Org org, Staff holder) {
        UUID role = UUID.randomUUID();
        IdentityStack.asOwner(
                "INSERT INTO access_role (id, tenant_id, name) VALUES ('" + role + "', '" + org.tenant()
                        + "', 'synthetic')",
                "INSERT INTO role_version (role_id, version, created_at) VALUES ('" + role + "', 1, now())",
                "INSERT INTO role_permission VALUES ('" + role + "', 1, 'identity:grant.write', true, false)",
                "INSERT INTO role_permission VALUES ('" + role + "', 1, 'identity:change.approve', true, false)",
                "UPDATE role_version SET published_at = now() WHERE role_id = '" + role + "'",
                "INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, scope_kind, created_at, "
                        + "confirmed, attested_epoch) VALUES ('" + UUID.randomUUID() + "', '" + holder.subject()
                        + "', '" + org.tenant() + "', '" + role + "', 1, 'TENANT', now(), true, 1)");
        return role;
    }

    private IdentityStack.Response disableByWorkload(Staff target) {
        return IdentityStack.call(
                stack.service,
                IdentityStack.SECURITY,
                "POST",
                "/subjects/containment",
                body("subjectId", target.subject(), "action", "DISABLE"));
    }

    /** A-STF-08: role withdrawal, factor reset and disabling by a workload. */
    @Test
    void theOtherRemovalPathsLeaveTwoAdministratorsToo() throws Exception {
        // Workload containment is limited by the hour: this test starts and leaves a window of its own.
        IdentityStack.CLOCK.advance(Duration.ofMinutes(61));
        for (int round = 0; round < 2; round++) {
            Tenant tenant = tenant();
            Org org = tenant.org();
            Staff three = AuthorityFixture.staff();
            UUID role = administratorRole(org, three);
            assertThat(administratorsOf(tenant, three)).isEqualTo(3);

            var answers = together(
                    2,
                    i -> i == 0
                            ? send(tenant.one(), "/roles/" + role + "/withdrawal", body("tenantId", org.tenant()))
                            : disableByWorkload(tenant.two()));

            assertThat(administratorsOf(tenant, three)).as(answers.toString()).isGreaterThanOrEqualTo(2);
        }

        // A factor reset is never refused; after it neither removal of the other administrator happens.
        Tenant tenant = tenant();
        Staff platformOne = platform();
        applied(decide(platform(), onStaff(platformOne, tenant.two(), "factor-reset")));
        assertThat(administrators(tenant.org())).isOne();
        assertThat(disableByWorkload(tenant.one()).status()).isEqualTo(409);
        assertThat(onStaff(platformOne, tenant.one(), "disable").status()).isIn(200, 409);
        assertThat(administrators(tenant.org())).isOne();
        IdentityStack.CLOCK.advance(Duration.ofMinutes(61));
    }

    private static long administratorsOf(Tenant tenant, Staff three) {
        return count(
                "SELECT count(DISTINCT g.subject_id) FROM access_grant g JOIN subject s ON s.id = g.subject_id "
                        + "JOIN role_version v ON v.role_id = g.role_id AND v.version = g.role_version "
                        + "WHERE g.tenant_id = ? AND g.revoked_at IS NULL AND v.withdrawn_at IS NULL "
                        + "AND s.state = 'ACTIVE' AND g.subject_id IN (?, ?, ?)",
                tenant.org().tenant(),
                tenant.one().subject(),
                tenant.two().subject(),
                three.subject());
    }

    @Test
    void theQueriesAnswerWhoHoldsWhatWaits() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff trader = AuthorityFixture.staff();
        AuthorityFixture.template(trader, org.tenant(), "a014", "BOOK", org.book());
        grant(tenant.one(), org, trader, spec("a014", "ALL_BOOKS", null));

        var roles = send(tenant.one(), "/roles/query", body("tenantId", org.tenant()));
        var book = send(tenant.one(), "/grants/query", body("tenantId", org.tenant(), "bookId", org.book()));
        var changes = send(tenant.one(), "/changes/query", body("tenantId", org.tenant()));

        assertThat(roles.body().toString()).contains("Trader", "Tenant Administrator");
        assertThat(book.body().toString())
                .contains("trading:instruct", "actorRef")
                .doesNotContain(trader.subject().toString());
        assertThat(changes.body().toString())
                .contains("GRANT", "ALL_BOOKS")
                .doesNotContain(
                        trader.subject().toString(), tenant.one().subject().toString());
        assertThat(send(trader, "/roles/query", body("tenantId", org.tenant())).status())
                .isEqualTo(404);
    }

    @Test
    void bulkRevocationEndsSessionsAndNothingElse() {
        Tenant tenant = tenant();
        Org org = tenant.org();
        Staff platform = platform();
        Staff trader = AuthorityFixture.staff();
        AuthorityFixture.template(trader, org.tenant(), "a014", "BOOK", org.book());
        Staff listed = AuthorityFixture.staff();
        String path = "/staff-sessions/revocations";
        var ofTenant = body("tenantId", org.tenant(), "incident", "INC-1", "reason", "synthetic");

        assertThat(send(tenant.one(), path, ofTenant).status()).isEqualTo(403);
        assertThat(send(platform, path, body("incident", "INC-1", "reason", "synthetic"))
                        .status())
                .isEqualTo(400);
        var ended = send(
                platform,
                path,
                body("subjects", List.of(listed.subject()), "incident", "INC-1", "reason", "synthetic"));
        assertThat(ended.body().path("ended").asInt()).isOne();
        assertThat(send(platform, path, ofTenant).body().path("ended").asInt()).isEqualTo(3);

        assertThat(state(trader)).isEqualTo("ACTIVE");
        assertThat(AuthorityFixture.change(stack, trader, org, "trading:instruct")
                        .status())
                .isIn(401, 403);
    }

    @Test
    void anOperatorChangeThatWouldJoinAPairIsNotPermitted() {
        Org org = AuthorityFixture.org();
        Staff person = AuthorityFixture.staff();
        UUID other = UUID.randomUUID();
        AuthorityFixture.template(person, org.tenant(), "a017", "BOOK", org.book());
        var question = body("tenantId", org.tenant(), "bookId", org.book(), "operatorId", other);
        var before =
                IdentityStack.call(stack.service, IdentityStack.WITNESS, "POST", "/operator-change-effects", question);
        assertThat(before.body().path("conflicts").asInt()).isZero();

        UUID role = UUID.randomUUID();
        IdentityStack.asOwner(
                "INSERT INTO access_role (id, tenant_id, name) VALUES ('" + role + "', '" + org.tenant()
                        + "', 'synthetic')",
                "INSERT INTO role_version (role_id, version, created_at) VALUES ('" + role + "', 1, now())",
                "INSERT INTO role_permission VALUES ('" + role + "', 1, 'models:write', true, false)",
                "UPDATE role_version SET published_at = now() WHERE role_id = '" + role + "'",
                "INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, scope_kind, operator_id, "
                        + "created_at, confirmed, attested_epoch) VALUES ('" + UUID.randomUUID() + "', '"
                        + person.subject() + "', '" + org.tenant() + "', '" + role + "', 1, 'OPERATOR_BOOKS', '"
                        + other + "', now(), true, 1)");
        var after =
                IdentityStack.call(stack.service, IdentityStack.WITNESS, "POST", "/operator-change-effects", question);

        assertThat(after.body().path("permitted").asBoolean()).isFalse();
        assertThat(after.body().path("conflicts").asInt()).isOne();
    }

    /** L1: a session that was used since it was read does not end for idleness. */
    @Test
    void aSessionRenewedMeanwhileDoesNotEndForIdleness() {
        Staff person = AuthorityFixture.staff();
        var sessions = stack.service.getBean(com.ebenyra.identity.application.port.Sessions.class);
        var read = sessions.find(TenancyStack.sha(person.handle())).orElseThrow();
        var now = IdentityStack.CLOCK.instant();

        assertThat(sessions.endIfIdleSince(read.id(), read.lastActivityAt().minusSeconds(1), "IDLE", now))
                .isFalse();
        assertThat(sessions.endIfIdleSince(read.id(), read.lastActivityAt(), "IDLE", now))
                .isTrue();
    }

    private IdentityStack.Response get(String path) {
        return IdentityStack.call(stack.service, IdentityStack.WITNESS, "GET", path, null);
    }
}
