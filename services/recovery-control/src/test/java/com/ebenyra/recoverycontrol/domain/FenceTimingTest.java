package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.recoverytrust.FenceTimeouts;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The quiet period counts on the transaction timeout that the services enforce, so it cannot be shorter. */
class FenceTimingTest {

    @Test
    void aTransactionTimeoutBelowThatOfTheServicesIsRefused() {
        Duration below = FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT.minusMillis(1);

        assertThatThrownBy(() -> new FenceTiming(Duration.ofSeconds(10), below))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least that of the services");
        assertThatThrownBy(() -> new FenceTiming(Duration.ofSeconds(10), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theValueOfTheServicesAndAnyLongerOneIsAccepted() {
        FenceTiming equal = new FenceTiming(Duration.ofSeconds(10), FenceTimeouts.SERVICE_TRANSACTION_TIMEOUT);
        FenceTiming longer = new FenceTiming(Duration.ofSeconds(10), Duration.ofSeconds(20));

        assertThat(equal.quietPeriod()).isEqualTo(Duration.ofSeconds(17));
        assertThat(longer.quietPeriod()).isEqualTo(Duration.ofSeconds(32));
    }
}
