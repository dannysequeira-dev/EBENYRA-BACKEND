package com.ebenyra.recoverycontrol.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** What stops the start when the anchor is turned on, and that off means off. */
class AnchorPropertiesTest {

    private static AnchorProperties on(String file, String key, String signing, boolean acknowledged) {
        return new AnchorProperties(true, file, key, signing, acknowledged, null, null);
    }

    @Test
    void anAnchorThatIsOffNeedsNothing() {
        assertThat(new AnchorProperties(false, null, null, null, false, null, null).enabled())
                .isFalse();
    }

    @Test
    void anAnchorThatIsOnNeedsItsFileItsKeysAndTheAcknowledgementOfWhatItIs() {
        assertThat(on("a.log", "key", "k.der", true).enabled()).isTrue();
        assertThatThrownBy(() -> on("a.log", "key", "k.der", false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sandbox-acknowledged");
        assertThatThrownBy(() -> on(null, "key", "k.der", true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> on("a.log", " ", "k.der", true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> on("a.log", "key", "", true)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theGraceIsNeverShorterThanTheVerificationInterval() {
        assertThatThrownBy(() ->
                        new AnchorProperties(true, "a", "k", "s", true, Duration.ofSeconds(10), Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class);
    }
}
