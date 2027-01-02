package com.ebenyra.identity.adapter.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.domain.Audience;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A flood at one tenant takes neither the places of another nor those of staff (A-AUT-15). */
class Argon2CapacityTest {

    @Test
    void aBusyRealmIsRefusedWhileStaffAndAnotherRealmStillHash() throws Exception {
        // Three places, one for staff, so one for each realm. Many iterations keep a place taken long enough.
        var hasher = new Argon2PasswordHasher(19_456, 100, 1, 3, 1, Duration.ofMillis(20));
        UUID busy = UUID.randomUUID();
        var holder = CompletableFuture.supplyAsync(() -> hasher.hash("the first of the flood", Audience.PLAYER, busy));
        TimeUnit.MILLISECONDS.sleep(300);

        assertThatThrownBy(() -> hasher.hash("the second of the flood", Audience.PLAYER, busy))
                .isInstanceOfSatisfying(
                        Problem.class, refused -> assertThat(refused.code()).isEqualTo("BUSY"));
        var other =
                CompletableFuture.supplyAsync(() -> hasher.hash("another tenant", Audience.PLAYER, UUID.randomUUID()));
        assertThat(hasher.hash("a member of staff", Audience.STAFF, null)).startsWith("$argon2id$");
        assertThat(other.get()).startsWith("$argon2id$");
        assertThat(holder.get()).startsWith("$argon2id$");
    }

    @Test
    void aFloodOfStaffLeavesPlayersTheirPlaces() throws Exception {
        var hasher = new Argon2PasswordHasher(19_456, 100, 1, 3, 1, Duration.ofMillis(20));
        var holder = CompletableFuture.supplyAsync(() -> hasher.hash("the first of staff", Audience.STAFF, null));
        TimeUnit.MILLISECONDS.sleep(300);

        assertThatThrownBy(() -> hasher.hash("the second of staff", Audience.STAFF, null))
                .isInstanceOf(Problem.class);
        var one = CompletableFuture.supplyAsync(() -> hasher.hash("a player", Audience.PLAYER, UUID.randomUUID()));
        assertThat(hasher.hash("another player", Audience.PLAYER, UUID.randomUUID()))
                .startsWith("$argon2id$");
        assertThat(one.get()).startsWith("$argon2id$");
        assertThat(holder.get()).startsWith("$argon2id$");
    }

    @Test
    void parametersBelowTheFloorDoNotStart() {
        assertThatThrownBy(() -> new Argon2PasswordHasher(19_455, 2, 1, 4, 1, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new Argon2PasswordHasher(19_456, 1, 1, 4, 1, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
    }
}
