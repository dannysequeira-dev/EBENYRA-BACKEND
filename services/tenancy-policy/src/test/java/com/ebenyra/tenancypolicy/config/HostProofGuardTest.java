package com.ebenyra.tenancypolicy.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.platform.TransportProperties;
import java.util.List;
import org.junit.jupiter.api.Test;

class HostProofGuardTest {

    private static TenancyProperties properties(String suffix) {
        return new TenancyProperties(1, List.of("pricing-engine"), List.of(), suffix, 100, 500);
    }

    @Test
    void theSyntheticProofStopsTheStartOutsideAnIsolatedSandbox() {
        var configuration = new TenancyConfiguration();

        assertThatThrownBy(() ->
                        configuration.hostProof(properties("synthetic.test"), new TransportProperties(false, "client")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("isolated sandboxes only");
        assertThat(configuration.hostProof(properties(""), new TransportProperties(false, "client")))
                .isNotNull();
        assertThat(configuration.hostProof(properties("synthetic.test"), new TransportProperties(true, null)))
                .isNotNull();
    }
}
