package com.ebenyra.marketpublication.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class EventBoardTest {

    private static final Instant NOW = Instant.parse("2027-01-01T12:00:00Z");
    private static final Duration AGE = Duration.ofSeconds(60);

    private static EventBoard on(String status) {
        return EventBoard.initial()
                .observed(new EventBoard.Sporting(status, 1), NOW)
                .putOn(0);
    }

    @Test
    void onlyAScheduledOrRunningEventIsOfferedAndOnlyWhileItsStatementIsFresh() {
        assertThat(on("SCHEDULED").visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.SCHEDULE);
        assertThat(on("IN_PROGRESS").visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.LIVE);
        assertThat(on("SCHEDULED").visibility(NOW.plus(AGE), AGE)).isEqualTo(EventBoard.Visibility.NONE);
        for (String status : new String[] {"DRAFT", "SUSPENDED", "POSTPONED"}) {
            assertThatThrownBy(() -> on(status)).hasMessageContaining("scheduled or running");
        }
    }

    @Test
    void offAlwaysWorksATerminalStatusStaysAndNothingGoesBack() {
        EventBoard live = on("IN_PROGRESS");
        EventBoard off = live.takeOff();
        assertThat(off.visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.NONE);
        assertThatThrownBy(() -> off.putOn(live.revision())).hasMessageContaining("another revision");

        EventBoard ended = live.observed(new EventBoard.Sporting("ENDED", 2), NOW);
        assertThat(ended.visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.NONE);
        assertThat(ended.observed(new EventBoard.Sporting("IN_PROGRESS", 3), NOW))
                .isEqualTo(ended);
        assertThatThrownBy(() -> ended.takeOff().putOn(ended.revision() + 1)).hasMessageContaining("stays off");
        assertThatThrownBy(() -> live.observed(new EventBoard.Sporting("SCHEDULED", 0), NOW))
                .hasMessageContaining("older revision");
    }

    @Test
    void nothingOfferedBeforeAChangeOfTheBoardCountsAfterIt() {
        EventBoard published = on("SCHEDULED");
        Offer offer = new Offer(Offer.State.OPEN, null, 1, 1, published.revision(), NOW.plus(AGE));
        assertThat(offer.available(published, published.visibility(NOW, AGE), NOW))
                .isTrue();

        EventBoard again = published.takeOff();
        again = again.putOn(again.revision());
        assertThat(offer.available(again, again.visibility(NOW, AGE), NOW)).isFalse();

        EventBoard paused = published.observed(new EventBoard.Sporting("POSTPONED", 2), NOW);
        EventBoard back = paused.observed(new EventBoard.Sporting("SCHEDULED", 3), NOW);
        assertThat(back.visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.SCHEDULE);
        assertThat(offer.available(back, back.visibility(NOW, AGE), NOW)).isFalse();
        assertThat(published
                        .observed(new EventBoard.Sporting("SCHEDULED", 1), NOW.plusSeconds(1))
                        .revision())
                .isEqualTo(published.revision());
    }

    @Test
    void aFactOnlyLowersAndNeverExtendsAuthority() {
        EventBoard live = on("IN_PROGRESS");
        assertThat(live.reported(new EventBoard.Sporting("ENDED", 1))).isEqualTo(live);

        EventBoard suspended = live.reported(new EventBoard.Sporting("SUSPENDED", 2));
        assertThat(suspended.visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.NONE);
        EventBoard resumed = suspended.reported(new EventBoard.Sporting("IN_PROGRESS", 3));
        assertThat(resumed.visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.NONE);
        assertThat(resumed.revision()).isGreaterThan(live.revision());

        EventBoard ended = live.reported(new EventBoard.Sporting("ENDED", 2));
        assertThat(ended.reported(new EventBoard.Sporting("IN_PROGRESS", 3))).isEqualTo(ended);
        assertThat(live.distrusted().visibility(NOW, AGE)).isEqualTo(EventBoard.Visibility.NONE);
    }
}
