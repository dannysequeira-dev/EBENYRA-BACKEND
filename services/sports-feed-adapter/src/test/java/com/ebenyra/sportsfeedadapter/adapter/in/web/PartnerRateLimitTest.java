package com.ebenyra.sportsfeedadapter.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class PartnerRateLimitTest {

    @Test
    void eachProviderHasItsOwnCountOfAMinute() {
        var limit = new PartnerRateLimit(2, Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThat(limit.admit("one")).isTrue();
        assertThat(limit.admit("one")).isTrue();
        assertThat(limit.admit("one")).isFalse();
        assertThat(limit.admit("two")).isTrue();
    }
}
