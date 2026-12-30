package com.ebenyra.tenancypolicy.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Vectors computed independently of this code (Python hashlib and struct). */
class CanonicalTest {

    @Test
    void theEncodingIsSortedAndLengthPrefixed() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("name", "\u00d1o \ud83c\udfc6");
        fields.put("a", "");

        assertThat(HexFormat.of().formatHex(Canonical.encode(fields)))
                .isEqualTo("000000016100000000000000046e616d6500000008c3916f20f09f8f86");
        assertThat(Canonical.digest(fields))
                .isEqualTo("f64ed5540e2c5530327cbcbeb45c49e3feaca5ac0f70e0abdf53c738c5179da3");
    }

    @Test
    void theChainStartsAtTheOriginOfItsEpoch() {
        String origin = Canonical.origin(7);

        assertThat(origin).isEqualTo("dec9d020499038a9e538bd4296996a86bff5e31c9aa9a22c915308b27d0192bd");
        assertThat(Canonical.chain(
                        origin,
                        7,
                        1,
                        "BOOK",
                        "00000000-0000-0000-0000-000000000001",
                        Map.of("state", "DRAFT", "version", "1")))
                .isEqualTo("dd33acce6c00978821fbc342f5fcebe23c84407f35de74cb278d8de8c16bf9d6");
    }

    @Test
    void theOwnUtf8MatchesThePlatformForAnyText() {
        Random random = new Random(12);
        for (int round = 0; round < 2_000; round++) {
            StringBuilder text = new StringBuilder();
            for (int i = random.nextInt(12); i > 0; i--) {
                text.append((char) (random.nextBoolean() ? random.nextInt(128) : random.nextInt(0x10000)));
            }
            assertThat(Canonical.utf8(text.toString()))
                    .isEqualTo(text.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
