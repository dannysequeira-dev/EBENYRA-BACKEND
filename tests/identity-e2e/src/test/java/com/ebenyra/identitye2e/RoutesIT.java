package com.ebenyra.identitye2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.tenancypolicy.config.HumanRoutes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Every handler of S01 is either a declared route of a person or a listed route of a workload. */
class RoutesIT {

    /** Called by a workload for itself, with a permission of its own. */
    private static final Set<String> OF_WORKLOADS = Set.of(
            "POST /internal/v1/tenancy/identity-witness/clearing",
            "GET /internal/v1/tenancy/directory",
            "GET /internal/v1/tenancy/directory/books/{id}",
            "GET /internal/v1/tenancy/directory/chain",
            "GET /internal/v1/tenancy/fences",
            "GET /internal/v1/tenancy/subject-security");

    private final TenancyStack stack = TenancyStack.shared();

    @Test
    void everyHandlerIsDeclaredForPeopleOrListedForWorkloads() {
        var mapping = stack.service.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        List<String> human = new ArrayList<>();
        List<String> other = new ArrayList<>();
        mapping.getHandlerMethods().forEach((info, handler) -> {
            if (!handler.getBeanType().getPackageName().startsWith("com.ebenyra.tenancypolicy")) {
                return;
            }
            for (String pattern : info.getPatternValues()) {
                for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                    (takesContext(handler) ? human : other).add(method + " " + pattern);
                }
            }
        });

        assertThat(other).containsExactlyInAnyOrderElementsOf(OF_WORKLOADS);
        assertThat(human)
                .containsExactlyInAnyOrderElementsOf(HumanRoutes.all().stream()
                        .map(route -> route.method() + " " + route.path())
                        .toList());
        for (DelegatedRoute route : HumanRoutes.all()) {
            assertThat(route.operation() == null).as(route.path()).isEqualTo("GET".equals(route.method()));
        }
    }

    @Test
    void aWorkloadTakesNoRouteOfAPerson() {
        for (DelegatedRoute route : HumanRoutes.all()) {
            String path = route.path()
                    .substring(TenancyStack.API.length())
                    .replaceAll("\\{[a-z]+}", UUID.randomUUID().toString());
            var answer = "GET".equals(route.method())
                    ? stack.get(TenancyStack.READER, path)
                    : stack.post(TenancyStack.READER, path, TenancyStack.body(UUID.randomUUID()));
            assertThat(answer.status()).as(route.path()).isIn(400, 403, 404);
        }
    }

    private static boolean takesContext(HandlerMethod handler) {
        return Arrays.stream(handler.getMethod().getParameterTypes()).anyMatch(DelegatedContext.class::equals);
    }
}
