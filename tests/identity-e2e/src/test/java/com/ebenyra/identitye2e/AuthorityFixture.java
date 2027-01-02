package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.IdentityStack.body;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.ContextVerifier;
import com.ebenyra.infrastructure.delegatedcontext.HttpKeySource;
import com.ebenyra.infrastructure.delegatedcontext.KeySet;
import com.ebenyra.infrastructure.delegatedcontext.RemoteClock;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Staff, roles and grants written by the owner of the database, so that a test starts from the authority that it needs,
 * and the organization as the stand-in directory states it.
 */
final class AuthorityFixture {

    private static final String REALM = "00000000-0000-4000-8000-0000000000f0";
    private static final String EPOCH = "(SELECT epoch FROM security_epoch)";

    /** A tenant of the directory. */
    record Org(UUID tenant, UUID operator, UUID book) {}

    record Staff(UUID subject, UUID session, String handle) {}

    /** The verifier of an owner, with a monotonic clock that a test moves. */
    record Owner(ContextVerifier verifier, KeySet keys, AtomicLong moved) {
        void advance(Duration duration) {
            moved.addAndGet(duration.toNanos());
        }
    }

    private AuthorityFixture() {}

    static Org org() {
        Org org = new Org(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        tenant(org.tenant(), "ACTIVE");
        book(org.tenant(), org.book(), org.operator(), "ACTIVE");
        IdentityStack.awaitDirectory();
        return org;
    }

    static void tenant(UUID tenant, String state) {
        IdentityStack.DIRECTORY.put("TENANT", tenant, Map.of("state", state, "confirmedEpoch", "1"));
    }

    static void book(UUID tenant, UUID book, UUID operator, String usableState) {
        IdentityStack.DIRECTORY.put(
                "BOOK",
                book,
                Map.of(
                        "tenantId",
                        tenant.toString(),
                        "operatorId",
                        operator.toString(),
                        "realmId",
                        UUID.randomUUID().toString(),
                        "usableState",
                        usableState,
                        "state",
                        usableState,
                        "confirmed",
                        "true"));
    }

    /** An active member of staff with a second factor and a session of level L2. */
    static Staff staff() {
        UUID subject = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String handle = "staff-" + UUID.randomUUID();
        String now = IdentityStack.CLOCK.instant().toString();
        IdentityStack.asOwner(
                "INSERT INTO subject VALUES ('" + subject + "', '" + REALM + "', 'ACTIVE', 1, 1, now(), NULL)",
                "INSERT INTO login_name VALUES ('" + subject + "', '" + REALM + "', '" + IdentityStack.email()
                        + "', now())",
                "INSERT INTO totp_factor (subject_id, secret, key_version, confirmed_at) VALUES ('" + subject
                        + "', decode('00', 'hex'), 1, now())",
                "INSERT INTO session (id, handle_digest, subject_id, realm_id, assurance, authenticated_at, "
                        + "created_at, last_activity_at, idle_seconds, expires_at, epoch) VALUES ('" + session + "', '"
                        + TenancyStack.sha(handle) + "', '" + subject + "', '" + REALM + "', 'L2', '" + now + "', '"
                        + now + "', '" + now + "', 900, timestamptz '" + now + "' + interval '8 hours', " + EPOCH
                        + ")");
        return new Staff(subject, session, handle);
    }

    /** A grant of a role of its own with these permissions. */
    static UUID grant(Staff staff, UUID tenant, String scope, UUID scopeId, String... permissions) {
        return grant(staff, tenant, scope, scopeId, false, permissions);
    }

    static UUID grant(Staff staff, UUID tenant, String scope, UUID scopeId, boolean auditor, String... permissions) {
        UUID role = UUID.randomUUID();
        UUID grant = UUID.randomUUID();
        String owner = tenant == null ? "NULL" : "'" + tenant + "'";
        if (tenant != null) {
            IdentityStack.asOwner("INSERT INTO tenant_access VALUES (" + owner + ", 1) ON CONFLICT DO NOTHING");
        }
        IdentityStack.asOwner(
                "INSERT INTO access_role (id, tenant_id, name, independent) VALUES ('" + role + "', " + owner
                        + ", 'synthetic', " + auditor + ")",
                "INSERT INTO role_version (role_id, version, created_at) VALUES ('" + role + "', 1, now())");
        for (String permission : permissions) {
            IdentityStack.asOwner(
                    "INSERT INTO role_permission VALUES ('" + role + "', 1, '" + permission + "', true, false)");
        }
        IdentityStack.asOwner("UPDATE role_version SET published_at = now() WHERE role_id = '" + role + "'");
        IdentityStack.asOwner("INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, "
                + "scope_kind, book_id, operator_id, created_at, confirmed, attested_epoch) VALUES ('" + grant + "', '"
                + staff.subject() + "', " + owner + ", '" + role + "', 1, '" + scope + "', "
                + ("BOOK".equals(scope) ? "'" + scopeId + "'" : "NULL") + ", "
                + ("OPERATOR_BOOKS".equals(scope) ? "'" + scopeId + "'" : "NULL") + ", now(), true, " + EPOCH + ")");
        return grant;
    }

    /** A grant of a template of the design, by its code. */
    static UUID template(Staff staff, UUID tenant, String code, String scope, UUID scopeId) {
        UUID grant = UUID.randomUUID();
        String owner = tenant == null ? "NULL" : "'" + tenant + "'";
        if (tenant != null) {
            IdentityStack.asOwner("INSERT INTO tenant_access VALUES (" + owner + ", 1) ON CONFLICT DO NOTHING");
        }
        IdentityStack.asOwner("INSERT INTO access_grant (id, subject_id, tenant_id, role_id, role_version, "
                + "scope_kind, book_id, operator_id, created_at, confirmed, attested_epoch) VALUES ('" + grant + "', '"
                + staff.subject() + "', " + owner + ", '" + role(code) + "', (SELECT max(version) FROM role_version "
                + "WHERE role_id = '" + role(code) + "' AND published_at IS NOT NULL), '" + scope + "', "
                + ("BOOK".equals(scope) ? "'" + scopeId + "'" : "NULL") + ", "
                + ("OPERATOR_BOOKS".equals(scope) ? "'" + scopeId + "'" : "NULL") + ", now(), true, " + EPOCH + ")");
        return grant;
    }

    static UUID role(String code) {
        return UUID.fromString("00000000-0000-4000-8000-00000000" + code);
    }

    static void revoke(UUID grant) {
        IdentityStack.asOwner("UPDATE access_grant SET revoked_at = now() WHERE id = '" + grant + "'");
    }

    static UUID restrict(Staff staff, UUID tenant, String kind, UUID book) {
        UUID restriction = UUID.randomUUID();
        IdentityStack.asOwner(
                "INSERT INTO restriction (id, subject_id, tenant_id, kind, book_id, created_at, lifted_at) VALUES ('"
                        + restriction + "', '" + staff.subject() + "', '" + tenant + "', '" + kind + "', "
                        + (book == null ? "NULL" : "'" + book + "'") + ", now(), NULL)");
        return restriction;
    }

    static Map<String, Object> evaluation(
            String handle, String scope, UUID tenant, UUID book, String accessClass, String... required) {
        Map<String, Object> request = body(
                "handle", handle,
                "target", "trading-operations",
                "required", List.of(required),
                "scopeKind", scope,
                "tenantId", tenant,
                "bookId", book,
                "accessClass", accessClass);
        if ("MUTATE".equals(accessClass)) {
            request.put("operation", "s13.instruction.give");
            request.put("operationKey", "key-1");
            request.put("requestHash", "a".repeat(64));
        }
        return request;
    }

    static RequestBinding binding() {
        return new RequestBinding("s13.instruction.give", "key-1", "a".repeat(64));
    }

    static IdentityStack.Response evaluate(IdentityStack stack, Map<String, Object> request) {
        return IdentityStack.call(stack.service, IdentityStack.GATEWAY, "POST", "/evaluations", request);
    }

    static IdentityStack.Response read(IdentityStack stack, Staff staff, Org org, String permission) {
        return evaluate(stack, evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "READ", permission));
    }

    static IdentityStack.Response change(IdentityStack stack, Staff staff, Org org, String permission) {
        return evaluate(stack, evaluation(staff.handle(), "BOOK", org.tenant(), org.book(), "MUTATE", permission));
    }

    static Map<String, Object> withOptional(Map<String, Object> request, String... optional) {
        Map<String, Object> more = new LinkedHashMap<>(request);
        more.put("optional", List.of(optional));
        return more;
    }

    static void expect(IdentityStack.Response response, int status, String code) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(status);
        assertThat(response.code()).isEqualTo(code);
    }

    /** An owner that reads the real key set of S02 as a workload. */
    static Owner owner(IdentityStack stack, String audience) {
        AtomicLong moved = new AtomicLong();
        String port = stack.service.getEnvironment().getProperty("local.server.port");
        RemoteClock clock = new RemoteClock(() -> System.nanoTime() + moved.get());
        KeySet keys = new KeySet(
                new HttpKeySource(
                        URI.create("http://127.0.0.1:" + port + IdentityStack.API + "/jwks"), IdentityStack.TRADING),
                clock,
                () -> System.nanoTime() + moved.get(),
                1);
        keys.refresh();
        return new Owner(new ContextVerifier(keys, audience), keys, moved);
    }
}
