package com.ebenyra.reconciliation.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What stops the start of a schedule, and that the defaults are bounded. */
class SweepPropertiesTest {

    private static SweepProperties of(boolean enabled, List<SweepProperties.Entry> scopes) {
        return new SweepProperties(enabled, null, scopes, null, null, null, null, null, null, null);
    }

    @Test
    void aScheduleThatIsOffNeedsNothingAndHasBoundedDefaults() {
        SweepProperties off = of(false, null);

        assertThat(off.enabled()).isFalse();
        assertThat(off.attempts()).isEqualTo(3);
        assertThat(off.lease()).isGreaterThan(off.scopeTimeout().multipliedBy(off.attempts()));
    }

    @Test
    void aScheduleThatIsOnNeedsTheScopesItRunsAndNothingIsAssumed() {
        assertThatThrownBy(() -> of(true, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("needs the scopes");
        assertThat(of(true, List.of(new SweepProperties.Entry(UUID.randomUUID(), UUID.randomUUID())))
                        .scopes())
                .hasSize(1);
        assertThatThrownBy(() -> of(true, List.of(new SweepProperties.Entry(UUID.randomUUID(), null))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theIntervalAndTheScopesAreBounded() {
        UUID id = UUID.randomUUID();
        List<SweepProperties.Entry> many = java.util.stream.IntStream.range(0, 201)
                .mapToObj(i -> new SweepProperties.Entry(id, UUID.randomUUID()))
                .toList();
        assertThatThrownBy(() -> of(false, many)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SweepProperties(
                        false, null, null, null, Duration.ofMillis(10), null, null, null, null, null))
                .isInstanceOf(IllegalStateException.class);
    }
}
