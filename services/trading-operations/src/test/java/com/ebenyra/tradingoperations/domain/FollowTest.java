package com.ebenyra.tradingoperations.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FollowTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final UUID MARKET = UUID.randomUUID();
    private static final UUID MODEL = UUID.randomUUID();
    private static final FollowRule.Source PROVIDER =
            new FollowRule.Source(FollowRule.Kind.PROVIDER, "synthetic", "main", null, null, null);
    private static final FollowRule.Source BOOK = new FollowRule.Source(
            FollowRule.Kind.BOOK, null, null, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

    private static FollowRule.Controlled fed(UUID sourceMarket) {
        return new FollowRule.Controlled(UUID.randomUUID(), 1, sourceMarket, null, null, null, null, null);
    }

    private static FollowRule.Controlled modelled(UUID model, int version, List<String> keys) {
        return new FollowRule.Controlled(UUID.randomUUID(), 1, null, model, version, keys, null, null);
    }

    private static FollowRule rule(FollowRule.Source source, FollowRule.Controlled... markets) {
        return new FollowRule(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                true,
                source,
                List.of(markets),
                1,
                "trader",
                "synthetic",
                NOW.plusSeconds(60),
                NOW);
    }

    @Test
    void aRuleSaysWhatItControlsAndWhereFrom() {
        var keys = List.of("OUTCOME:OVER");
        assertThatCode(() -> rule(PROVIDER, fed(null), modelled(MODEL, 1, keys)).requireWellFormed())
                .doesNotThrowAnyException();
        assertThatCode(() -> rule(BOOK, fed(MARKET)).requireWellFormed()).doesNotThrowAnyException();

        for (FollowRule refused : List.of(
                rule(PROVIDER),
                rule(PROVIDER, modelled(MODEL, 1, keys)),
                rule(PROVIDER, fed(MARKET)),
                rule(BOOK, fed(null)),
                rule(PROVIDER, fed(null), modelled(MODEL, 1, List.of())),
                rule(PROVIDER, fed(null), modelled(MODEL, 1, keys), modelled(MODEL, 2, keys)),
                rule(
                        new FollowRule.Source(FollowRule.Kind.PROVIDER, "synthetic", null, null, null, null),
                        fed(null)))) {
            assertThatThrownBy(refused::requireWellFormed).isInstanceOf(Problem.class);
        }
    }

    @Test
    void aFollowedLineIsNamedOnlyWithWhereItMayGo() {
        var bounds = new FollowRule.LineBounds("-10", "10", "1.5");
        assertThatCode(() -> rule(PROVIDER, anchor(true, bounds)).requireWellFormed())
                .doesNotThrowAnyException();

        for (FollowRule refused : List.of(
                rule(PROVIDER, anchor(true, null)),
                rule(PROVIDER, anchor(false, bounds)),
                rule(PROVIDER, anchor(true, new FollowRule.LineBounds("10", "-10", "1"))),
                rule(PROVIDER, anchor(true, new FollowRule.LineBounds("-10", "10", "0"))),
                rule(PROVIDER, anchor(true, new FollowRule.LineBounds("-10", "ten", "1"))),
                rule(BOOK, anchor(true, bounds)))) {
            assertThatThrownBy(refused::requireWellFormed).isInstanceOf(Problem.class);
        }
    }

    private static FollowRule.Controlled anchor(boolean follows, FollowRule.LineBounds bounds) {
        return new FollowRule.Controlled(UUID.randomUUID(), 1, null, null, null, null, follows, bounds);
    }

    @Test
    void inputsAdvanceOnlyWhenSomethingIsNewAndNothingIsOlder() {
        UUID other = UUID.randomUUID();
        var used = Map.of(MARKET, input("5", 10), other, input("9", 10));

        assertThat(origin(Map.of(MARKET, input("5", 10), other, input("9", 10))).advances(used))
                .isFalse();
        assertThat(origin(Map.of(MARKET, input("6", 11), other, input("9", 10))).advances(used))
                .isTrue();
        assertThat(origin(Map.of(MARKET, input("6", 11), other, input("8", 9))).advances(used))
                .isFalse();
        assertThat(origin(Map.of(MARKET, input("1", 1))).advances(Map.of())).isTrue();
    }

    @Test
    void aLockHoldsUntilItsExpiryOrItsRelease() {
        Lock held = lock(true, NOW.plusSeconds(10));
        assertThat(held.holds(NOW)).isTrue();
        assertThat(held.holds(NOW.plusSeconds(10))).isFalse();
        assertThat(held.freedAt()).isEqualTo(NOW.plusSeconds(10));

        Lock released = lock(false, null);
        assertThat(released.holds(NOW)).isFalse();
        assertThat(released.freedAt()).isEqualTo(NOW);
    }

    private static Lock lock(boolean locked, Instant until) {
        return new Lock(UUID.randomUUID(), UUID.randomUUID(), MARKET, 1, locked, until, "trader", "news", NOW);
    }

    private static FollowOrigin.Input input(String reference, long second) {
        return new FollowOrigin.Input(reference, NOW.plusSeconds(second));
    }

    private static FollowOrigin origin(Map<UUID, FollowOrigin.Input> inputs) {
        return new FollowOrigin(UUID.randomUUID(), UUID.randomUUID(), 1, NOW, null, inputs);
    }

    @Test
    void aFollowedLineMovesOnlyWithinWhatItsRuleStates() {
        var bounds = new FollowRule.LineBounds("-10", "10", "1.5");

        assertThat(bounds.permits("-3.5", "-4.5")).isTrue();
        assertThat(bounds.permits("-1", "0.5")).isTrue();
        // A lost decimal point, a step too far, a line outside the range and one that is no quarter.
        assertThat(bounds.permits("-3.5", "-35")).isFalse();
        assertThat(bounds.permits("-3.5", "-5.25")).isFalse();
        assertThat(bounds.permits("9.5", "10.25")).isFalse();
        assertThat(bounds.permits("2.5", "2.6")).isFalse();
        assertThat(bounds.permits(null, "2.5")).isFalse();
    }
}
