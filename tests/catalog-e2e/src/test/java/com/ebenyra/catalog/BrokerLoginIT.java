package com.ebenyra.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.messaging.BrokerProperties;
import com.ebenyra.infrastructure.messaging.MessagingAutoConfiguration;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The broker login of a service: what it may contain, what it shows, and where it may travel unsecured. */
class BrokerLoginIT {

    private static BrokerProperties login(String principal, String secret) {
        return new BrokerProperties("broker:9092", Duration.ofMillis(1), Map.of(), principal, secret);
    }

    @Test
    void nothingThatCouldEndTheLoginStatementIsAccepted() {
        for (String unsafe : new String[] {"a\"b", "a\\b", "a;b", "a\nb", ""}) {
            assertThatThrownBy(() -> login("pricing-engine", unsafe)).isInstanceOf(IllegalStateException.class);
        }
        for (String unsafe : new String[] {"a\"b", "a;b", "a b"}) {
            assertThatThrownBy(() -> login(unsafe, "secret")).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> login("pricing-engine", null)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theSecretIsNotShownAndTravelsUnsecuredOnlyWhereThatIsAllowed() {
        BrokerProperties broker = login("pricing-engine", "a-secret-value");

        assertThat(broker.client()).containsEntry("security.protocol", "SASL_PLAINTEXT");
        assertThat(broker.toString()).contains("pricing-engine").doesNotContain("a-secret-value", "LoginModule");
        assertThatThrownBy(() -> new MessagingAutoConfiguration(broker, false))
                .isInstanceOf(IllegalStateException.class);
    }
}
