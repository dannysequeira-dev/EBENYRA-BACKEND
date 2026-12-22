package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The control head that the gate follows is read strictly: a head that cannot be read is never followed. */
class FenceCoordinatorTest {

    @Test
    void theSequenceOfAHeadIsReadStrictly() {
        assertThat(FenceCoordinator.sequence("0:" + "0".repeat(64))).isZero();
        assertThat(FenceCoordinator.sequence("42:abc")).isEqualTo(42);
        assertThat(FenceCoordinator.sequence("999999999999999999:x")).isEqualTo(999_999_999_999_999_999L);

        assertThat(FenceCoordinator.sequence(null)).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence("")).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence(":abc")).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence("x:abc")).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence("-1:abc")).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence("1000000000000000000:x")).isEqualTo(-1);
        assertThat(FenceCoordinator.sequence("12")).isEqualTo(-1);
    }
}
