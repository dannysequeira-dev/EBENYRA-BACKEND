package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext.PrincipalKind;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** The reads of a book through a context (A-PLY-13, A-MCH-03), and what S14 and S35 offer to people. */
class DelegatedReadIT {

    private static final String EDGE = "synthetic-edge-token";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static CatalogStack stack;
    private static Authority authority;
    private static ConfigurableApplicationContext experience;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        authority = new Authority(stack.tenant, stack.book);
        List<String> args = new ArrayList<>(List.of("--EBENYRA_CALLER_EDGE_SHA256=" + CatalogStack.sha(EDGE)));
        args.addAll(List.of(authority.keys()));
        experience = ExperienceView.start(stack, args.toArray(String[]::new));
    }

    @AfterAll
    static void stop() {
        experience.close();
        authority.close();
        stack.close();
    }

    private static int read(String path, String context) {
        var request = HttpRequest.newBuilder(URI.create(CatalogStack.url(experience) + path))
                .header("Authorization", "Bearer " + EDGE);
        if (context != null) {
            request.header(DelegatedContext.HEADER, context);
        }
        try {
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String context(PrincipalKind kind, String subject, String permission) {
        return authority.context("experience-query", kind, subject, Set.of(permission), null);
    }

    @Test
    void aVisitorReadsTheViewOfTheBookOfTheContextAndNothingElse() {
        String visitor = context(PrincipalKind.ANONYMOUS, "anonymous", "experience:read");
        String events = "/v1/events" + stack.scopeQuery();

        assertThat(read(events, visitor)).isEqualTo(200);
        assertThat(read(events, null)).isEqualTo(401);
        assertThat(read("/v1/events?tenantId=" + stack.tenant + "&bookId=" + UUID.randomUUID(), visitor))
                .isIn(403, 404);
        assertThat(read("/v1/staff/trading/ticker" + stack.scopeQuery(), visitor))
                .isEqualTo(403);
        assertThat(read(
                        "/v1/staff/trading/ticker" + stack.scopeQuery(),
                        context(PrincipalKind.STAFF, "p-1", "trading:ticker")))
                .isEqualTo(200);
        assertThat(read("/v1/realtime/sessions", visitor)).isEqualTo(401);
    }

    private static String shape(String method, String path, String operation) {
        return method + " " + path.replaceAll("\\{[^}]+}", "{}") + " " + operation;
    }

    private static List<String> offered(String upstream) {
        return EdgeOperations.all().stream()
                .filter(operation -> operation.kind() == EdgeOperation.Kind.DELEGATED
                        && operation.upstream().equals(upstream))
                .map(operation -> shape(operation.method(), operation.target(), operation.operation()))
                .toList();
    }

    private static List<String> admitted(List<DelegatedRoute> routes) {
        return routes.stream()
                .map(route -> shape(route.method(), route.path(), route.operation()))
                .toList();
    }

    /** What S14 and S35 admit from a delegating caller is exactly what the gateway offers, by the same names. */
    @Test
    void theTableOfTheGatewayMatchesTheRoutesOfTheOwners() {
        assertThat(offered(EdgeOperations.BOARD))
                .containsExactlyInAnyOrderElementsOf(admitted(com.ebenyra.marketpublication.config.HumanRoutes.all()));
        assertThat(offered(EdgeOperations.READS))
                .containsExactlyInAnyOrderElementsOf(admitted(com.ebenyra.experiencequery.config.HumanRoutes.all()));
    }
}
