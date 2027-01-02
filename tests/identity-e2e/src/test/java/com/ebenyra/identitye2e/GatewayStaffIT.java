package com.ebenyra.identitye2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Staff through the real gateway, S02 and S01: exchange, command at the owner, the scopes of a person and the end of
 * their way in. Also that the table of the gateway and the routes of the owners name the same operations.
 */
class GatewayStaffIT {

    private static final String SESSION = "__Host-ebenyra-staff";
    private static final JointIT.Link TO_S01 = new JointIT.Link();
    private static final JointIT.Link TO_S02 = new JointIT.Link();

    private static ConfigurableApplicationContext identity;
    private static ConfigurableApplicationContext tenancy;
    private static ConfigurableApplicationContext gateway;

    @BeforeAll
    static void start() {
        TenancyStack.shared();
        IdentityStack.shared();
        IdentityStack.DIRECTORY.down = true;
        forgetDirectory();
        identity = IdentityStack.start(
                1,
                GatewayFixture.presenting(
                        "--EBENYRA_TENANCY_URL=" + TO_S01.url(),
                        "--ebenyra.auth.callers.api-gateway.permissions=identity:evaluate,identity:edge",
                        "--ebenyra.auth.callers.tenancy-policy.permissions=identity:security-chain.read,"
                                + "identity:staff-security.read,identity:tenant-recovery.read,identity:operator-change,"
                                + "identity:standing-authority"));
        TO_S02.target = "http://localhost:" + identity.getEnvironment().getProperty("local.server.port");
        tenancy = TenancyStack.start(
                JointIT.None.class,
                1,
                "--EBENYRA_CALLER_EDGE_SHA256=" + TenancyStack.sha(IdentityStack.GATEWAY),
                "--EBENYRA_CALLER_IDENTITY_SHA256=" + TenancyStack.sha(IdentityStack.DIRECTORY_TOKEN),
                "--ebenyra.tenancy.identity-url=" + TO_S02.url(),
                "--ebenyra.tenancy.identity-token=" + IdentityStack.WITNESS,
                "--ebenyra.delegated-context.jwks-url=" + TO_S02.url() + "/internal/v1/identity/jwks",
                "--ebenyra.delegated-context.jwks-token=" + IdentityStack.WITNESS);
        TO_S01.target = TenancyStack.url(tenancy);
        gateway = GatewayFixture.start(TO_S02.target, TO_S01.target, null);
    }

    @AfterAll
    static void stop() {
        gateway.close();
        tenancy.close();
        identity.close();
        forgetDirectory();
        IdentityStack.DIRECTORY.down = false;
    }

    private static void forgetDirectory() {
        IdentityStack.asOwner(
                "ALTER TABLE directory_witness DISABLE TRIGGER directory_witness_keep",
                "DELETE FROM directory_witness",
                "ALTER TABLE directory_witness ENABLE TRIGGER directory_witness_keep");
    }

    private static GatewayFixture.Answer command(
            AuthorityFixture.Staff staff, String scope, String path, Object... entries) {
        Map<String, Object> body = TenancyStack.body(null, entries);
        return GatewayFixture.send(
                gateway,
                GatewayFixture.STAFF_HOST,
                "/staff/v1/organization" + path,
                SESSION + "=" + staff.handle(),
                new LinkedHashMap<>(body),
                "Ebenyra-Scope",
                scope);
    }

    private static GatewayFixture.Answer ok(GatewayFixture.Answer answer) {
        assertThat(answer.status()).as(answer.body().toString()).isEqualTo(200);
        return answer;
    }

    @Test
    void staffCommandTheOwnerThroughTheGatewayUntilTheirSessionEnds() {
        UUID tenant = UUID.randomUUID();
        var platform = AuthorityFixture.staff();
        AuthorityFixture.template(platform, null, "a001", "PLATFORM", null);
        var administrator = AuthorityFixture.staff();
        AuthorityFixture.template(administrator, tenant, "a010", "TENANT", null);

        ok(command(platform, "platform", "/tenants", "tenantId", tenant, "name", "Edge"));
        IdentityStack.awaitDirectory();
        ok(command(
                platform,
                "platform",
                "/tenants/" + tenant + "/state",
                "state",
                "ACTIVE",
                "expectedVersion",
                TenancyStack.count("SELECT version FROM tenant WHERE id = ?", tenant)));
        IdentityStack.awaitDirectory();
        ok(command(
                administrator,
                "tenant/" + tenant,
                "/operators",
                "tenantId",
                tenant,
                "operatorId",
                UUID.randomUUID(),
                "name",
                "Operator"));

        var scopes = ok(GatewayFixture.send(
                gateway,
                GatewayFixture.STAFF_HOST,
                "/staff/v1/me/scopes",
                SESSION + "=" + administrator.handle(),
                null));
        assertThat(scopes.body().path("scopes").toString())
                .contains(tenant.toString(), "tenancy:org.write")
                .doesNotContain("PLATFORM");

        // Another tenant is not seen.
        assertThat(command(
                                administrator,
                                "tenant/" + UUID.randomUUID(),
                                "/operators",
                                "tenantId",
                                tenant,
                                "operatorId",
                                UUID.randomUUID(),
                                "name",
                                "X")
                        .status())
                .isEqualTo(404);

        ok(GatewayFixture.send(
                gateway,
                GatewayFixture.STAFF_HOST,
                "/staff/v1/me/sessions/sign-out",
                SESSION + "=" + administrator.handle(),
                Map.of()));
        var after = command(
                administrator,
                "tenant/" + tenant,
                "/operators",
                "tenantId",
                tenant,
                "operatorId",
                UUID.randomUUID(),
                "name",
                "Late");
        assertThat(after.status() + " " + after.code()).isEqualTo("401 UNAUTHENTICATED");
    }

    private static String shape(String method, String path, String operation) {
        return method + " " + path.replaceAll("\\{[^}]+}", "{}") + " " + operation;
    }

    private static List<String> owner(List<DelegatedRoute> routes) {
        return routes.stream()
                .map(route -> shape(route.method(), route.path(), route.operation()))
                .toList();
    }

    /** What the owners admit from a delegating caller is exactly what the gateway offers, by the same names. */
    @Test
    void theTableOfTheGatewayMatchesTheRoutesOfTheOwnersAndTheCeilingOfS02() {
        List<String> expected = new ArrayList<>(owner(com.ebenyra.tenancypolicy.config.HumanRoutes.all()));
        expected.addAll(owner(com.ebenyra.playeraccount.config.HumanRoutes.all()));
        var delegated = EdgeOperations.all().stream()
                .filter(operation -> operation.kind() == EdgeOperation.Kind.DELEGATED)
                .toList();

        // The routes of S14 and S35 are compared where those services run, in the catalog tests.
        var here = Set.of(EdgeOperations.TENANCY, EdgeOperations.PLAYERS);
        assertThat(delegated.stream()
                        .filter(o -> here.contains(o.upstream()))
                        .map(o -> shape(o.method(), o.target(), o.operation())))
                .containsExactlyInAnyOrderElementsOf(expected);
        var presented = GatewayFixture.shippedTargets();
        for (EdgeOperation operation : delegated) {
            assertThat(presented.get(operation.upstream()))
                    .as(operation.path())
                    .containsAll(operation.required())
                    .containsAll(operation.optional());
        }
    }
}
