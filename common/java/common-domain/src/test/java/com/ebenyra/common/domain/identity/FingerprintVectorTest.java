package com.ebenyra.common.domain.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Fixed inputs and outputs of the fingerprints that are stored and compared again later: request hashes, derived
 * identifiers and digests. The expected values were computed outside the Java code. A move or refactor that changes
 * any of them would break the replay of stored rows.
 */
class FingerprintVectorTest {

    @Test
    void aRequestHashIsStable() {
        assertThat(RequestHash.of("HOLD", "00000000-0000-0000-0000-000000000001", "1050", "XTS"))
                .isEqualTo("473d1cae5479143d910aef78890a4eaa2fb6903481018fa34a569a9cb2f037d6");
    }

    @Test
    void aRequestHashCountsUtf16UnitsAndMarksNulls() {
        assertThat(RequestHash.of("é€😀", null, "", "a;b:c", "7"))
                .isEqualTo("3703b2d2fe6507e4b35ed62f47c95bef3c052c39efe8bc825e4c2517bfe63233");
    }

    @Test
    void aDerivedIdIsStable() {
        assertThat(DerivedId.of("journal/1", "tenant-a", "book-a", "key-1"))
                .isEqualTo(UUID.fromString("c816216d-a224-8ba1-989a-2e4ec72d0044"));
    }

    @Test
    void aDigestIsSha256OfTheUtf8Text() {
        assertThat(Digests.sha256Hex("ebenyra"))
                .isEqualTo("d9be96b0d6fa47c269fa0f26717de94e81de9cf85276fcd547269e57fc3d74ba");
    }
}
