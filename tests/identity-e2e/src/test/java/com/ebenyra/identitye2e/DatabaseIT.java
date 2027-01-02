package com.ebenyra.identitye2e;

import static com.ebenyra.identitye2e.TenancyStack.count;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Tenant;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What the database refuses whatever the application does, and how ORM and SQL share a transaction. */
class DatabaseIT {

    private static TenancyStack stack;

    @BeforeAll
    static void start() {
        stack = TenancyStack.shared();
    }

    /** Runs as the runtime role, naming a tenant or platform for the transaction. */
    private static void asRuntime(String scope, String sql) throws SQLException {
        try (Connection connection = TenancyStack.connect("app")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT set_config('ebenyra.tenant', '" + scope + "', true)");
                statement.execute(sql);
            } finally {
                connection.rollback();
            }
        }
    }

    private static long visible(String scope, String sql) throws SQLException {
        try (Connection connection = TenancyStack.connect("app")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                if (scope != null) {
                    statement.execute("SELECT set_config('ebenyra.tenant', '" + scope + "', true)");
                }
                try (ResultSet rows = statement.executeQuery(sql)) {
                    rows.next();
                    return rows.getLong(1);
                }
            } finally {
                connection.rollback();
            }
        }
    }

    private static void denied(String sql, String because) {
        assertThatThrownBy(() -> asRuntime("platform", sql))
                .as(sql)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining(because);
    }

    /** The tables of the identity witness (V2, V3) against the runtime role. */
    @Test
    void theRuntimeRoleCannotEraseWhatWitnessesS02() throws SQLException {
        String denied = "permission denied";
        for (String table : List.of(
                "identity_witness",
                "staff_security_copy",
                "tenant_recovery_key_copy",
                "tenant_mark_copy",
                "identity_witness_clearing")) {
            denied("DELETE FROM " + table, denied);
            denied("TRUNCATE " + table, denied);
        }
        denied("UPDATE staff_security_copy SET type = 'x'", denied);
        denied("UPDATE tenant_mark_copy SET marked_at = now()", denied);
        denied("UPDATE identity_witness_clearing SET number = 0", denied);

        String raise = "UPDATE identity_witness SET flagged_at = now(), epoch = 7, number = 3 WHERE id = 1";
        String lower = "UPDATE identity_witness SET flagged_at = NULL WHERE id = 1";
        try (Connection connection = TenancyStack.connect("app")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute(raise);
                var before = connection.setSavepoint();
                assertThatThrownBy(() -> statement.execute(lower)).hasMessageContaining("alarm");
                connection.rollback(before);
                statement.execute("INSERT INTO identity_witness_clearing (statement_id, epoch, number, digest) "
                        + "SELECT gen_random_uuid(), epoch, number, digest FROM identity_witness");
                statement.execute(lower);
            } finally {
                connection.rollback();
            }
        }
        // A tenant context sees no copy of another tenant.
        asRuntime(
                "platform",
                "INSERT INTO tenant_mark_copy (tenant_id, marked_at) VALUES ('" + UUID.randomUUID() + "', now())");
        assertThat(visible(UUID.randomUUID().toString(), "SELECT count(*) FROM tenant_mark_copy"))
                .isZero();
    }

    @Test
    void theRuntimeRoleCannotRewriteWhatIsFixed() {
        var org = stack.org().active();
        String denied = "permission denied";
        denied("UPDATE security_epoch SET epoch = 99", denied);
        denied("UPDATE tenant SET name = 'x' WHERE id = '" + org.tenant + "'", denied);
        denied("UPDATE book SET tenant_id = '" + UUID.randomUUID() + "' WHERE id = '" + org.book + "'", denied);
        denied("DELETE FROM tenant WHERE id = '" + org.tenant + "'", denied);
        denied("DELETE FROM outbox_event", denied);
        denied("UPDATE policy_value SET value = 'x'", denied);
        denied("UPDATE directory_change SET record = '{}'", denied);
        denied("UPDATE change_decision SET approver = 'x'", denied);
        denied("TRUNCATE audit_record", denied);
        denied("UPDATE audit_record SET reason = 'x'", denied);
        denied("DELETE FROM audit_record", denied);
        denied("UPDATE book SET realm_id = NULL WHERE id = '" + org.book + "'", "fixed after its first activation");
        denied("UPDATE book_fence SET version = 1 WHERE book_id = '" + org.book + "'", "only moves forward");
        denied("UPDATE policy_version SET state = 'SUBMITTED' WHERE state = 'SUBMITTED'", "never changes");
        denied(
                "INSERT INTO policy_value SELECT bundle_key, number, tenant_id, 'presentation.theme', 'x' "
                        + "FROM policy_version WHERE state = 'SUBMITTED' LIMIT 1",
                "takes no further value");
        denied("DELETE FROM policy_live WHERE effective_from <= now()", "never withdrawn");
        denied(
                "INSERT INTO policy_live SELECT bundle_key, now(), number, tenant_id FROM policy_version LIMIT 1",
                "starts in the future");
        denied("UPDATE directory_head SET position = 0", "only moves forward");
        denied("UPDATE operator_assignment SET valid_to = NULL WHERE book_id = '" + org.book + "'", "only closed");
    }

    @Test
    void theExclusionConstraintsRefuseOverlappingIntervals() {
        var org = stack.org().active();
        denied(
                "INSERT INTO operator_assignment (id, tenant_id, book_id, operator_id, valid_from, recorded_by) "
                        + "VALUES (gen_random_uuid(), '" + org.tenant + "', '" + org.book + "', '" + org.operator
                        + "', now(), 'x')",
                "operator_assignment_no_overlap");
        denied(
                "INSERT INTO jurisdiction_binding (id, tenant_id, book_id, jurisdiction, valid_from, recorded_by) "
                        + "VALUES (gen_random_uuid(), '" + org.tenant + "', '" + org.book + "', 'AR', now(), 'x')",
                "jurisdiction_binding_no_overlap");
        assertThat(TenancyStack.value("SELECT extname FROM pg_extension WHERE extname = 'btree_gist'"))
                .isEqualTo("btree_gist");
    }

    @Test
    void aChildNeverBelongsToAParentOfAnotherTenantAndNobodyDecidesTheirOwnRequest() {
        var one = stack.org();
        var two = stack.org();
        denied(
                "INSERT INTO brand (id, tenant_id, book_id, name, state, version) VALUES (gen_random_uuid(), '"
                        + two.tenant + "', '" + one.book + "', 'x', 'ACTIVE', 1)",
                "foreign key");
        var requested = one.requestJurisdiction("AR");
        denied(
                "INSERT INTO change_decision (change_id, tenant_id, decision, requester, approver, digest, reason) "
                        + "VALUES ('" + requested.text("changeId") + "', '" + one.tenant + "', 'APPROVE', "
                        + "'sandbox-organizer', 'sandbox-organizer', '" + requested.text("digest") + "', 'x')",
                "change_decision_two_people");
    }

    @Test
    void rowLevelSecurityShowsTheNamedTenantOnly() throws SQLException {
        var one = stack.org();
        var two = stack.org();
        for (String table : new String[] {"tenant", "operator", "book", "outbox_event", "directory_change"}) {
            assertThat(visible(null, "SELECT count(*) FROM " + table)).as(table).isZero();
        }
        assertThat(visible(one.tenant.toString(), "SELECT count(*) FROM book")).isOne();
        assertThat(visible(one.tenant.toString(), "SELECT count(*) FROM book WHERE tenant_id = '" + two.tenant + "'"))
                .isZero();
        assertThatThrownBy(() -> asRuntime(
                        one.tenant.toString(),
                        "INSERT INTO operator (id, tenant_id, name, state, version) VALUES (gen_random_uuid(), '"
                                + two.tenant + "', 'x', 'ACTIVE', 1)"))
                .hasMessageContaining("row-level security");
        assertThat(visible("platform", "SELECT count(*) FROM book WHERE tenant_id = '" + two.tenant + "'"))
                .isOne();
    }

    @Test
    void aTenantRemovesNoRowWithoutTenantAndNoRowOfAnother() throws SQLException {
        var one = stack.org();
        String bundle = "JURISDICTION:ZZ";
        TenancyStack.asOwner(
                "INSERT INTO policy_bundle (bundle_key, level) VALUES ('" + bundle
                        + "', 'JURISDICTION') ON CONFLICT DO NOTHING",
                "INSERT INTO policy_version (bundle_key, number, tenant_id, state, digest, author, reason) VALUES ('"
                        + bundle + "', 1, NULL, 'DRAFT', repeat('0', 64), 'x', 'x') ON CONFLICT DO NOTHING",
                "INSERT INTO policy_live (bundle_key, effective_from, number, tenant_id) VALUES ('" + bundle
                        + "', now() + interval '2 days', 1, NULL)");
        String delete = "DELETE FROM policy_live WHERE bundle_key = '" + bundle + "'";

        assertThat(removed(one.tenant.toString(), delete)).isZero();
        assertThat(removed("platform", delete)).isOne();
    }

    /** How many rows the runtime role would remove; nothing is committed. */
    private static int removed(String scope, String sql) throws SQLException {
        try (Connection connection = TenancyStack.connect("app")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT set_config('ebenyra.tenant', '" + scope + "', true)");
                return statement.executeUpdate(sql);
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void ormAndSqlCommitAndRollBackTogether() {
        var org = stack.org();
        TenancyStack.asOwner(
                "CREATE OR REPLACE FUNCTION test_fail() RETURNS trigger LANGUAGE plpgsql AS "
                        + "'BEGIN RAISE EXCEPTION ''synthetic failure''; END'",
                "CREATE TRIGGER test_fail BEFORE INSERT ON audit_record FOR EACH ROW EXECUTE FUNCTION test_fail()");
        String state = TenancyStack.state();
        try {
            // The ORM write of the tenant and the SQL of facts, directory and receipt precede the failure.
            var response = org.tenantState("ACTIVE");
            assertThat(response.status()).isGreaterThanOrEqualTo(500);
            assertThat(TenancyStack.state()).isEqualTo(state);
        } finally {
            TenancyStack.asOwner("DROP TRIGGER test_fail ON audit_record", "DROP FUNCTION test_fail()");
        }
    }

    @Test
    void anEntityIsReadAgainAfterSqlAndAStaleWriteIsRefused() {
        var org = stack.org();
        var transaction = stack.service.getBean(UnitOfWork.class);
        var context = stack.service.getBean(TransactionContext.class);
        var organization = stack.service.getBean(Organization.class);
        String bump = "UPDATE tenant SET version = version + 1 WHERE id = '" + org.tenant + "'";

        transaction.run(() -> {
            context.tenant(org.tenant);
            long before = organization.tenant(org.tenant).orElseThrow().version();
            TenancyStack.asOwner(bump);
            assertThat(organization.tenant(org.tenant).orElseThrow().version()).isEqualTo(before + 1);
        });

        assertThatThrownBy(() -> transaction.run(() -> {
                    context.tenant(org.tenant);
                    Tenant seen = organization.tenant(org.tenant).orElseThrow();
                    TenancyStack.asOwner(bump);
                    organization.save(seen.with(TenantState.ACTIVE, 1));
                }))
                .isInstanceOf(RuntimeException.class);
        assertThat(TenancyStack.value("SELECT state FROM tenant WHERE id = ?", org.tenant))
                .isEqualTo("PROVISIONING");
        assertThat(count("SELECT version FROM tenant WHERE id = ?", org.tenant)).isEqualTo(3);
    }
}
