package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The bounds on the tickets of one scope: the defaults, the ceilings and the rate of the refusal entries. */
class TicketLimitsTest {

    @Test
    void theDefaultsAreFiveOutstandingAndAHundredInAll() {
        TicketLimits defaults = TicketLimits.defaults();
        assertThat(defaults.maxOutstandingPerScope()).isEqualTo(5);
        assertThat(defaults.maxPerScope()).isEqualTo(100);
    }

    @Test
    void aBoundThatIsNotPositiveOrAboveItsCeilingOrBackwardsIsNotABound() {
        assertThatThrownBy(() -> new TicketLimits(0, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(5, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(-1, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(TicketLimits.CEILING_OUTSTANDING_PER_SCOPE + 1, 500))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(5, TicketLimits.CEILING_PER_SCOPE + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TicketLimits(Long.MAX_VALUE, Long.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
        // More outstanding than the scope may ever take is a contradiction.
        assertThatThrownBy(() -> new TicketLimits(6, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new TicketLimits(TicketLimits.CEILING_OUTSTANDING_PER_SCOPE, TicketLimits.CEILING_PER_SCOPE)
                        .maxPerScope())
                .isEqualTo(500);
    }

    @Test
    void aRefusalIsEnteredFirstAndThenOncePerInterval() {
        Instant first = Instant.parse("2026-01-01T00:00:00Z");
        assertThat(TicketLimits.refusalLogDue(null, first)).isTrue();
        assertThat(TicketLimits.refusalLogDue(first, first)).isFalse();
        assertThat(TicketLimits.refusalLogDue(
                        first, first.plus(TicketLimits.REFUSAL_LOG_INTERVAL).minusNanos(1)))
                .isFalse();
        assertThat(TicketLimits.refusalLogDue(first, first.plus(TicketLimits.REFUSAL_LOG_INTERVAL)))
                .isTrue();
        assertThat(TicketLimits.REFUSAL_LOG_INTERVAL).isEqualTo(Duration.ofMinutes(15));
    }
}
