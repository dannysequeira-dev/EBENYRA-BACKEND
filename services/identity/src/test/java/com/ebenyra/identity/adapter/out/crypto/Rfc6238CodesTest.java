package com.ebenyra.identity.adapter.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Appendix B of RFC 6238, the SHA-1 column. */
class Rfc6238CodesTest {

    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void theVectorsOfTheRfc() {
        long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
        String[] codes = {"94287082", "07081804", "14050471", "89005924", "69279037", "65353130"};
        for (int i = 0; i < times.length; i++) {
            assertThat(Rfc6238Codes.code(SECRET, times[i] / 30, 8)).isEqualTo(codes[i]);
            assertThat(new Rfc6238Codes().step(SECRET, codes[i].substring(2), Instant.ofEpochSecond(times[i])))
                    .hasValue(times[i] / 30);
        }
    }

    @Test
    void oneStepOfDifferenceIsAcceptedAndNoMore() {
        var codes = new Rfc6238Codes();
        String code = Rfc6238Codes.code(SECRET, 100, 6);

        assertThat(codes.step(SECRET, code, Instant.ofEpochSecond(99 * 30))).hasValue(100);
        assertThat(codes.step(SECRET, code, Instant.ofEpochSecond(101 * 30))).hasValue(100);
        assertThat(codes.step(SECRET, code, Instant.ofEpochSecond(102 * 30))).isEmpty();
        assertThat(codes.step(SECRET, "", Instant.ofEpochSecond(3000))).isEmpty();
        assertThat(codes.text(SECRET)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    }
}
