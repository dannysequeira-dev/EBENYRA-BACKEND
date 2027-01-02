package com.ebenyra.marketpublication.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F012-02: the order of statements, epoch first. */
class FenceTest {

    private static final Fence OPEN = new Fence(2, 5, true);
    private static final Fence BLOCKED = new Fence(2, 5, false);

    @Test
    void theFirstStatementIsKept() {
        assertThat(Fence.judge(null, OPEN)).isEqualTo(new Fence.Judged(OPEN, true, false));
    }

    @Test
    void anOlderVersionOrEpochIsIgnoredAltogether() {
        assertThat(Fence.judge(BLOCKED, new Fence(2, 4, true))).isEqualTo(new Fence.Judged(BLOCKED, false, false));
        assertThat(Fence.judge(BLOCKED, new Fence(1, 900, true))).isEqualTo(new Fence.Judged(BLOCKED, false, false));
    }

    @Test
    void aLaterEpochReplacesWhateverWasHeld() {
        Fence restored = new Fence(3, 1, true);
        assertThat(Fence.judge(BLOCKED, restored)).isEqualTo(new Fence.Judged(restored, true, false));
    }

    @Test
    void oneNumberWithTwoStatesStaysBlocked() {
        assertThat(Fence.judge(OPEN, BLOCKED)).isEqualTo(new Fence.Judged(BLOCKED, true, true));
        assertThat(Fence.judge(BLOCKED, OPEN)).isEqualTo(new Fence.Judged(BLOCKED, true, true));
        assertThat(Fence.judge(OPEN, OPEN)).isEqualTo(new Fence.Judged(OPEN, true, false));
    }
}
