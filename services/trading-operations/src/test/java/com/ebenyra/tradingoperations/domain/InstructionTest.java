package com.ebenyra.tradingoperations.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InstructionTest {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");

    private static MarketChange change(UUID market, MarketChange.Strategy strategy, int selections) {
        return new MarketChange(
                market,
                1,
                strategy,
                java.util.Collections.nCopies(selections, new MarketChange.Odds("OUTCOME:OVER", "-110")),
                0L,
                null,
                null,
                "trader",
                null,
                null,
                null,
                null);
    }

    private static Instruction received(Instruction.Type type, MarketChange... changes) {
        return Instruction.received(
                UUID.randomUUID(),
                "key",
                UUID.randomUUID(),
                type,
                "operations",
                "synthetic",
                1L,
                List.of(changes),
                NOW,
                null);
    }

    @Test
    void theTypeFixesTheStrategyAndAOneSideAdjustmentNamesOneSelection() {
        UUID market = UUID.randomUUID();
        received(Instruction.Type.ADJUST_SELECTION_ODDS, change(market, MarketChange.Strategy.MANUAL_ONE_SIDE, 1));

        assertThatThrownBy(() -> received(
                        Instruction.Type.ADJUST_SELECTION_ODDS,
                        change(market, MarketChange.Strategy.MANUAL_ONE_SIDE, 2)))
                .hasMessageContaining("Too many");
        assertThatThrownBy(() ->
                        received(Instruction.Type.SET_MODEL_STRATEGY, change(market, MarketChange.Strategy.MANUAL, 2)))
                .hasMessageContaining("strategy");
        assertThatThrownBy(() -> received(
                        Instruction.Type.SET_MARKET_PRICES,
                        change(market, MarketChange.Strategy.MANUAL, 2),
                        change(market, MarketChange.Strategy.MANUAL, 2)))
                .hasMessageContaining("once");
    }

    @Test
    void anInstructionIsDecidedOnce() {
        Instruction open = received(
                Instruction.Type.SET_MARKET_PRICES, change(UUID.randomUUID(), MarketChange.Strategy.MANUAL, 2));
        Instruction rejected = open.rejected("VERSION_CONFLICT", NOW);

        assertThat(rejected.state()).isEqualTo(Instruction.State.REJECTED);
        assertThatThrownBy(() -> rejected.calculated(UUID.randomUUID(), List.of(), NOW))
                .hasMessageContaining("already decided");
    }
}
