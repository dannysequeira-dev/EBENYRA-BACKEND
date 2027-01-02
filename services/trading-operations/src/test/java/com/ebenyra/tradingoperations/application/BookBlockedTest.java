package com.ebenyra.tradingoperations.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** How far apart a blocked book is asked again. */
class BookBlockedTest {

    private static final Instant LAST = Instant.parse("2026-12-27T12:00:00Z");

    private static boolean holds(int refusals, Duration later) {
        return BookBlocked.holds(refusals, LAST, LAST.plus(later));
    }

    @Test
    void theDistanceDoublesUpToFiveMinutes() {
        assertThat(holds(0, Duration.ZERO)).isFalse();
        assertThat(holds(1, Duration.ofSeconds(29))).isTrue();
        assertThat(holds(1, Duration.ofSeconds(30))).isFalse();
        assertThat(holds(2, Duration.ofSeconds(59))).isTrue();
        assertThat(holds(2, Duration.ofSeconds(60))).isFalse();
        assertThat(holds(1000, Duration.ofSeconds(299))).isTrue();
        assertThat(holds(1000, Duration.ofMinutes(5))).isFalse();
    }
}
