package com.ebenyra.sportsfeedadapter.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class FeedRulesTest {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
    private static final Proposal.Limits LIMITS = new Proposal.Limits(Duration.ofSeconds(60), Duration.ofSeconds(5));

    private static Proposal proposal(Instant observed, Instant expires, Proposal.Selection... selections) {
        return new Proposal(
                1,
                "synthetic-reference-a",
                "prices",
                "quote-1",
                1,
                "1",
                observed,
                expires,
                "fixture-1",
                "total-25",
                Proposal.OddsFormat.AMERICAN,
                List.of(selections),
                "synthetic");
    }

    private static Proposal decimal(String odds) {
        return new Proposal(
                1,
                "a",
                "s",
                "m",
                1,
                "1",
                NOW,
                NOW.plusSeconds(1),
                "e",
                "x",
                Proposal.OddsFormat.DECIMAL,
                List.of(selection("over", odds)),
                "synthetic");
    }

    private static Proposal.Selection selection(String id, String odds) {
        return new Proposal.Selection(id, odds);
    }

    @Test
    void aGapLastsUntilEveryMissingMessageArrivedAndNothingGoesBack() {
        StreamState state = StreamState.initial().accepted(100, "100");

        assertThat(state.step(101)).isEqualTo(StreamState.Step.ACCEPT);
        assertThat(state.step(100)).isEqualTo(StreamState.Step.STALE);
        assertThat(state.step(103)).isEqualTo(StreamState.Step.GAP);
        StreamState gapped = state.missing(103);
        assertThat(gapped.gap()).isTrue();
        assertThat(gapped.missing(102)).isEqualTo(gapped);
        assertThat(gapped.accepted(101, "101").gap()).isTrue();
        assertThat(gapped.accepted(101, "101").accepted(102, "102").accepted(103, "103"))
                .isEqualTo(new StreamState(103, "103", 103, gapped.revision() + 1));
        assertThat(gapped.accepted(200, "200").gap()).isFalse();
        assertThat(state.missing(1_000_000_000L).gapThrough()).isEqualTo(10_100);
    }

    @Test
    void staleFutureAndLongLivedProposalsAreRefused() {
        Proposal.Selection over = selection("over", "-115");
        proposal(NOW, NOW.plusSeconds(15), over).requireFresh(NOW, LIMITS);
        assertThatThrownBy(() -> proposal(NOW.minusSeconds(30), NOW, over).requireFresh(NOW, LIMITS))
                .hasMessageContaining("expired");
        assertThatThrownBy(() ->
                        proposal(NOW.plusSeconds(6), NOW.plusSeconds(20), over).requireFresh(NOW, LIMITS))
                .hasMessageContaining("future");
        assertThatThrownBy(() -> proposal(NOW, NOW.plusSeconds(61), over).requireFresh(NOW, LIMITS))
                .hasMessageContaining("longer");
        assertThatThrownBy(() -> proposal(NOW, NOW.plusSeconds(15), selection("over", "115")))
                .hasMessageContaining("odds");
        for (String odds : new String[] {"0", "1", "1.000", "0.5", "02"}) {
            assertThatThrownBy(() -> decimal(odds)).hasMessageContaining("odds");
        }
        decimal("1.000001");
        assertThatThrownBy(() -> proposal(NOW, NOW.plusSeconds(15), over, over)).hasMessageContaining("once");
    }

    @Test
    void theHashIgnoresTheOrderOfSelections() {
        Instant expires = NOW.plusSeconds(15);
        assertThat(proposal(NOW, expires, selection("over", "-115"), selection("under", "-105"))
                        .hash())
                .isEqualTo(proposal(NOW, expires, selection("under", "-105"), selection("over", "-115"))
                        .hash())
                .isNotEqualTo(proposal(NOW, expires, selection("over", "-116"), selection("under", "-105"))
                        .hash());
    }

    @Test
    void onlyVersionTwoStatesTheLineAndItsHashCoversIt() {
        Proposal plain = decimal("1.91");

        assertThat(versioned(plain, 2, "2.5").hash())
                .isNotEqualTo(versioned(plain, 2, "3").hash());
        assertThat(versioned(plain, 1, null).hash()).isEqualTo(plain.hash());
        assertThat(versioned(plain, 2, "-3.5").mainLine()).isEqualTo("-3.5");
        assertThatThrownBy(() -> versioned(plain, 1, "2.5")).hasMessageContaining("version 2 states the main line");
        assertThatThrownBy(() -> versioned(plain, 2, null)).hasMessageContaining("version 2 states the main line");
        assertThatThrownBy(() -> versioned(plain, 2, "two")).hasMessageContaining("version 2 states the main line");
    }

    private static Proposal versioned(Proposal from, int version, String mainLine) {
        return new Proposal(
                version,
                from.providerId(),
                from.streamId(),
                from.messageId(),
                from.sequence(),
                from.cursor(),
                from.observedAt(),
                from.expiresAt(),
                from.externalEventId(),
                from.externalMarketId(),
                from.oddsFormat(),
                from.selections(),
                from.reason(),
                mainLine);
    }
}
