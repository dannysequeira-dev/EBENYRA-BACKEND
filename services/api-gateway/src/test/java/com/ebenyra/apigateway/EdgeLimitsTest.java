package com.ebenyra.apigateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** The places of people: by source before S02 has answered, then by person, tenant, book and service. */
class EdgeLimitsTest {

    private static final GatewayService.ScopeLimits SCOPES = new GatewayService.ScopeLimits(2, 1, 100, 100);

    private static GatewayService service(int perSecond, int inFlight, int perCaller) {
        return new GatewayService(
                forward -> null,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                new GatewayService.Limits(perSecond, inFlight, perCaller, 10));
    }

    private static void refused(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void oneSourceHasItsPlacesAndItsRateAndAnotherIsNotHeldBack() {
        var gateway = service(3, 10, 2);
        var first = gateway.admitSource("10.0.0.1");
        var second = gateway.admitSource("10.0.0.1");

        refused(() -> gateway.admitSource("10.0.0.1"), "BUSY");
        gateway.admitSource("10.0.0.2").close();
        first.close();
        gateway.admitSource("10.0.0.1").close();
        second.close();
        refused(() -> gateway.admitSource("10.0.0.1"), "RATE_LIMITED");
    }

    @Test
    void oneBookCannotTakeWhatItsTenantAndAnotherBookHave() {
        var gateway = service(100, 10, 10);
        var held = gateway.admitPerson("p1", "t1", "b1", "player-account", SCOPES);

        refused(() -> gateway.admitPerson("p2", "t1", "b1", "player-account", SCOPES), "BUSY");
        var other = gateway.admitPerson("p2", "t1", "b2", "player-account", SCOPES);
        refused(() -> gateway.admitPerson("p3", "t1", "b3", "player-account", SCOPES), "BUSY");
        gateway.admitPerson("p3", "t2", "b4", "player-account", SCOPES).close();
        held.close();
        other.close();
        gateway.admitPerson("p3", "t1", "b1", "player-account", SCOPES).close();
    }

    /** Nothing that is unproven, and no number of player sources, takes the places kept for staff. */
    @Test
    void staffAreAdmittedWhileManyPlayerSourcesHoldEveryPlaceTheyCanHave() {
        var gateway = service(1000, 32, 12);
        var held = new ArrayList<GatewayService.Permit>();
        for (int source = 0; source < 12; source++) {
            held.add(gateway.admitSource("player " + source, false, true));
        }
        refused(() -> gateway.admitSource("one more", false, true), "BUSY");
        for (int source = 0; source < 12; source++) {
            held.add(gateway.admitSource("signed in " + source, false, false));
        }
        refused(() -> gateway.admitSource("one more", false, false), "BUSY");

        held.add(gateway.admitSource("staff sign-in", true, true));
        for (int source = 0; source < 7; source++) {
            held.add(gateway.admitSource("staff " + source, true, false));
        }
        held.forEach(GatewayService.Permit::close);
        gateway.admitSource("one more", false, true).close();
    }

    /** Invented staff cookies from many sources are unproven, and leave places for staff that S02 has accepted. */
    @Test
    void aFloodOfInventedStaffCookiesLeavesPlacesForProvenStaff() {
        var gateway = service(1000, 32, 12);
        var held = new ArrayList<GatewayService.Permit>();
        for (int source = 0; source < 24; source++) {
            held.add(gateway.admitSource("player " + source, false, false));
        }
        for (int source = 0; source < 4; source++) {
            held.add(gateway.admitSource("invented " + source, true, true));
        }
        refused(() -> gateway.admitSource("invented again", true, true), "BUSY");
        for (int source = 0; source < 4; source++) {
            held.add(gateway.admitSource("staff " + source, true, false));
        }
        held.forEach(GatewayService.Permit::close);
    }

    @Test
    void oneSourceHasOnlyAFewUnprovenPlaces() {
        var gateway = service(1000, 32, 12);
        for (int i = 0; i < 4; i++) {
            gateway.admitSource("10.0.0.1", false, true);
        }
        refused(() -> gateway.admitSource("10.0.0.1", false, true), "BUSY");
        gateway.admitSource("10.0.0.1", false, false).close();
    }
}
