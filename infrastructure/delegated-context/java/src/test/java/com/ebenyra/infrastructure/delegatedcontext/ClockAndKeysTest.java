package com.ebenyra.infrastructure.delegatedcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** F012-07 (A-CLK-01) and the life of the key set (A-MCH-09, verifier side). */
class ClockAndKeysTest {

    @Test
    void anchorsAtTheMidpointAndAdvancesByTheOwnClock() {
        AtomicLong nanos = new AtomicLong();
        RemoteClock clock = new RemoteClock(nanos::get);
        assertThat(clock.now()).isEmpty();

        nanos.set(Duration.ofSeconds(4).toNanos());
        assertThat(clock.measured(0, nanos.get(), Signing.S02_TIME)).isTrue();

        // Half of the round trip has passed since S02 read its clock.
        assertThat(clock.now()).contains(Signing.S02_TIME.plusSeconds(2));
        assertThat(clock.difference(Signing.S02_TIME.plusSeconds(62))).contains(Duration.ofSeconds(60));
        nanos.addAndGet(Duration.ofMinutes(10).toNanos() - Duration.ofSeconds(2).toNanos());
        assertThat(clock.now()).isPresent();
        nanos.addAndGet(1);
        assertThat(clock.now()).isEmpty();
    }

    @Test
    void aRoundTripAboveFourSecondsLeavesNoTime() {
        AtomicLong nanos = new AtomicLong();
        RemoteClock clock = new RemoteClock(nanos::get);
        clock.measured(0, 0, Signing.S02_TIME);

        assertThat(clock.measured(0, Duration.ofSeconds(4).toNanos() + 1, Signing.S02_TIME))
                .isFalse();
        assertThat(clock.now()).isEmpty();
    }

    @Test
    void aRemovedKeyStopsAtTheNextReadAndASetIsKeptForTenMinutes() {
        Signing s02 = new Signing();
        KeySet keys = s02.keys(1, new RemoteClock(s02.nanos::get));

        s02.down = true;
        s02.advance(Duration.ofMinutes(10));
        keys.refresh();
        assertThat(keys.trusted("k1").epoch()).isEqualTo(3);
        s02.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> keys.trusted("k1")).isInstanceOf(ContextRefused.class);

        s02.down = false;
        keys.refresh();
        assertThat(keys.trusted("k1")).isNotNull();
        s02.published.clear();
        s02.published.add(Signing.key("k2").toPublicJWK().toJSONObject());
        keys.refresh();
        assertThatThrownBy(() -> keys.trusted("k1")).hasMessage("KEY");
    }

    @Test
    void anUnknownKeyCausesOneMoreReadAtMostEveryFiveSeconds() {
        Signing s02 = new Signing();
        KeySet keys = s02.keys(1, new RemoteClock(s02.nanos::get));
        s02.published.add(Signing.key("k2").toPublicJWK().toJSONObject());

        assertThatThrownBy(() -> keys.trusted("k2")).hasMessage("KEY");
        assertThat(s02.fetches).isEqualTo(1);
        s02.advance(Duration.ofSeconds(5));
        assertThat(keys.trusted("k2")).isNotNull();
        assertThat(s02.fetches).isEqualTo(2);
    }

    @Test
    void aPrivateKeyInTheAnswerIsNotTaken() {
        Signing s02 = new Signing();
        s02.published.clear();
        s02.published.add(s02.key.toJSONObject());
        KeySet keys = s02.keys(1, new RemoteClock(s02.nanos::get));

        assertThatThrownBy(() -> keys.trusted("k1")).hasMessage("KEY");
    }
}
