package com.ebenyra.marketpublication.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** D012-22: a takedown credential is protective, of one book and expiring. */
class TakedownCredentialsTest {

    private static final String DIGEST = "a".repeat(64);
    private static final Instant EXPIRY = Instant.parse("2027-02-01T00:00:00Z");
    private static final List<String> PROTECTIVE = List.of("board:read", "board:withdraw");

    private static void require(List<String> permissions, List<String> scopes, boolean all, Instant expiry) {
        var client = new ServiceAuthProperties.Client(DIGEST, null, permissions, scopes, all, expiry);
        TakedownCredentials.require(new ServiceAuthProperties(Map.of("takedown-night", client)));
    }

    @Test
    void onlyAProtectiveBoundedAndExpiringCredentialStarts() {
        String book = "00000000-0000-4000-8000-00000000000a/00000000-0000-4000-8000-00000000000b";
        require(PROTECTIVE, List.of(book), false, EXPIRY);
        for (Runnable refused : new Runnable[] {
            () -> require(List.of("board:write"), List.of(book), false, EXPIRY),
            () -> require(PROTECTIVE, List.of(), true, EXPIRY),
            () -> require(PROTECTIVE, List.of(book, book.replace('b', 'c')), false, EXPIRY),
            () -> require(PROTECTIVE, List.of(book), false, null)
        }) {
            assertThatThrownBy(refused::run).isInstanceOf(IllegalStateException.class);
        }
    }
}
