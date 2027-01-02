package com.ebenyra.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SourceAddressTest {

    @Test
    void addressesAreReadStrictlyAndKeyedByTheirNetwork() {
        assertThat(SourceAddress.network("192.0.2.1")).contains("v4:192.0.2.1");
        assertThat(SourceAddress.network("::ffff:192.0.2.1")).contains("v4:192.0.2.1");
        assertThat(SourceAddress.network("0:0:0:0:0:FFFF:c000:0201")).contains("v4:192.0.2.1");
        assertThat(SourceAddress.network("2001:DB8:1:2::1")).contains("v6:2001:db8:1:2/64");
        assertThat(SourceAddress.network("2001:0db8:0001:0002:ffff:ffff:ffff:ffff"))
                .contains("v6:2001:db8:1:2/64");
        assertThat(SourceAddress.coarse("192.0.2.77")).isEqualTo("192.0.2.0");
        assertThat(SourceAddress.coarse("2001:db8:1:2::1")).isEqualTo("2001:db8:1::");
        for (String bad : new String[] {
            null,
            "",
            " 192.0.2.1",
            "192.0.2",
            "192.0.2.256",
            "192.0.02.1",
            "1.2.3.4.5",
            "::1::2",
            "1:2:3:4:5:6:7",
            "1:2:3:4:5:6:7:8:9",
            "1:2:3:4::5:6:7:8",
            "fe80::1%eth0",
            "12345::",
            "::ffff:192.0.2",
            "localhost"
        }) {
            assertThat(SourceAddress.network(bad)).as(String.valueOf(bad)).isEmpty();
        }
    }
}
