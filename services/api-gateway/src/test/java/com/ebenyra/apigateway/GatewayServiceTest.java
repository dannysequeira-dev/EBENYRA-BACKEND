package com.ebenyra.apigateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The places and the rate that bound what one instance takes on. */
class GatewayServiceTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private static Actor caller(String name) {
        return new Actor() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public boolean has(String permission) {
                return true;
            }
        };
    }

    private static GatewayService gateway(GatewayService.Limits limits) {
        return new GatewayService(forward -> null, FIXED, limits);
    }

    private static final Routes.Match EVENTS =
            Routes.find("GET", "/player/v1/events").orElseThrow();
    private static final Routes.Match HISTORY =
            Routes.find("GET", "/staff/v1/trading/history").orElseThrow();

    private static String refusal(GatewayService gateway, String name, Routes.Match match) {
        try {
            gateway.admit(caller(name), match);
            return "admitted";
        } catch (Problem refused) {
            return refused.code();
        }
    }

    @Test
    void aCallerAServiceAndTheInstanceEachHaveOnlySoManyPlaces() {
        var gateway = gateway(new GatewayService.Limits(100, 3, 2, 2));
        var first = gateway.admit(caller("a"), EVENTS);
        gateway.admit(caller("a"), HISTORY);
        assertThat(refusal(gateway, "a", HISTORY)).isEqualTo("BUSY");
        gateway.admit(caller("b"), EVENTS);
        assertThat(refusal(gateway, "c", HISTORY)).isEqualTo("BUSY");

        first.close();

        // A refusal took nothing: the place that was freed is there to be had.
        assertThat(refusal(gateway, "c", HISTORY)).isEqualTo("admitted");
    }

    @Test
    void aCallerHasOnlySoManyRequestsInASecond() {
        var gateway = gateway(new GatewayService.Limits(2, 10, 10, 10));
        gateway.admit(caller("a"), EVENTS).close();
        gateway.admit(caller("a"), EVENTS).close();

        assertThatThrownBy(() -> gateway.admit(caller("a"), EVENTS))
                .isInstanceOfSatisfying(
                        Problem.class, refused -> assertThat(refused.code()).isEqualTo("RATE_LIMITED"));
        assertThat(refusal(gateway, "b", EVENTS)).isEqualTo("admitted");
    }
}
