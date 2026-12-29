package com.ebenyra.marketpublication.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PricedMarketTest {

    @Test
    void aStoredTypeThatNamesNoSportIsNoType() {
        var stored = new PricedMarket(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                UUID.randomUUID(),
                Instant.EPOCH,
                List.of(),
                "{}",
                null,
                null,
                null,
                null,
                new PricedMarket.Typing(null, UUID.randomUUID(), 1, "REGULATION"));

        assertThat(stored.typing()).isNull();
    }
}
