package com.ebenyra.infrastructure.delegatedcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** F012-01 (A-BND-01). The expected digests were computed outside this code, from the text of the decision. */
class RequestBindingTest {

    private static final byte[] BODY = "{\"idempotencyKey\":\"k-1\"}".getBytes(StandardCharsets.UTF_8);
    private static final String PATH = "/internal/v1/books/42/suspension";

    private static String hash(String method, String path, String query, byte[] body) {
        return RequestBinding.hash(method, path, query, body);
    }

    @Test
    void matchesTheVectorInAnyOrderOfTheQuery() {
        String expected = "5e6b99632cb5841b57e440cd1860075d9f00f0eeeedeca4507adcaef556bdbec";

        assertThat(hash("POST", PATH, "b=2&a=%C3%A9+x&a=1", BODY)).isEqualTo(expected);
        assertThat(hash("POST", PATH, "a=1&&a=%C3%A9%20x&b=2", BODY)).isEqualTo(expected);
        assertThat(RequestBinding.derivedKey("provider-1", "tenant", "7"))
                .isEqualTo("7989cbd1f1eca8703d5622f2deecfb55583ca5acde6e15215fc14c1f62cbb16c");
    }

    @Test
    void changesWithEveryPart() {
        String base = hash("POST", PATH, "a=1", BODY);

        assertThat(hash("PUT", PATH, "a=1", BODY)).isNotEqualTo(base);
        assertThat(hash("POST", PATH + "/", "a=1", BODY)).isNotEqualTo(base);
        assertThat(hash("POST", PATH, "a=2", BODY)).isNotEqualTo(base);
        assertThat(hash("POST", PATH, null, BODY)).isNotEqualTo(base);
        assertThat(hash("POST", PATH, "a=1", new byte[0])).isNotEqualTo(base);
        // No two queries share an encoding.
        assertThat(hash("POST", PATH, "ab=c", BODY)).isNotEqualTo(hash("POST", PATH, "a=bc", BODY));
        assertThat(hash("POST", PATH, "a=b%26c%3Dd", BODY)).isNotEqualTo(hash("POST", PATH, "a=b&c=d", BODY));
        assertThat(RequestBinding.derivedKey("ab", "c")).isNotEqualTo(RequestBinding.derivedKey("a", "bc"));
    }

    @Test
    void refusesAMalformedQuery() {
        assertThatThrownBy(() -> hash("GET", PATH, "a=%zz", BODY)).isInstanceOf(ContextRefused.class);
    }
}
