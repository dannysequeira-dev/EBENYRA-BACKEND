package com.ebenyra.apigateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.apigateway.adapter.in.web.GatewayRouteSource;
import com.ebenyra.infrastructure.edgeauthentication.EdgeAuthentication;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRoute;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A group of routes is used by people only once it is named; until then it keeps its workload tokens. */
class RouteGroupsTest {

    private static List<EdgeAuthentication> doors(Set<String> groups, String method, String path) {
        return new GatewayRouteSource("staff.synthetic.test", "partner.synthetic.test", true, groups)
                .routes().routes().stream()
                        .filter(route -> route.method().equals(method)
                                && route.path().matcher(path).matches())
                        .map(EdgeRoute::authentication)
                        .toList();
    }

    @Test
    void eachGroupChangesItsRoutesAndNoOthers() {
        String board = "/staff/v1/board/events/00000000-0000-4000-8000-000000000001";
        String events = "/player/v1/events";
        String ticker = "/staff/v1/trading/ticker";

        assertThat(doors(Set.of(), "POST", board)).containsExactly(EdgeAuthentication.WORKLOAD);
        assertThat(doors(Set.of(), "GET", events)).containsExactly(EdgeAuthentication.WORKLOAD);
        assertThat(doors(Set.of(), "GET", ticker)).containsExactly(EdgeAuthentication.WORKLOAD);
        assertThat(doors(Set.of(), "POST", "/staff/v1/board/takedown")).isEmpty();

        assertThat(doors(Set.of("board"), "POST", board)).containsExactly(EdgeAuthentication.SESSION);
        assertThat(doors(Set.of("board"), "GET", events)).containsExactly(EdgeAuthentication.WORKLOAD);
        assertThat(doors(Set.of("experience"), "GET", events)).containsExactly(EdgeAuthentication.SESSION_OR_ANONYMOUS);
        assertThat(doors(Set.of("experience"), "GET", ticker)).containsExactly(EdgeAuthentication.WORKLOAD);
        assertThat(doors(Set.of("ticker"), "GET", ticker)).containsExactly(EdgeAuthentication.SESSION);
    }

    @Test
    void anUnknownGroupStopsTheGateway() {
        assertThatThrownBy(() -> doors(Set.of("live"), "GET", "/player/v1/events"))
                .isInstanceOf(IllegalStateException.class);
    }
}
