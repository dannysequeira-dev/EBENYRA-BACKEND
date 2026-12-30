package com.ebenyra.tenancypolicy.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** F012-05, seeded: the same statements in any order answer the same, and a lower level never widens. */
class PolicyResolutionTest {

    private static Statement said(Level level, PolicyKey key, String value) {
        return new Statement(level, level.name(), 1, key, value);
    }

    @Test
    void nothingStatedLeavesEveryMandatoryKeyUnresolved() {
        EffectivePolicy policy = PolicyResolution.resolve(List.of());

        assertThat(policy.values()).isEmpty();
        assertThat(policy.unresolved())
                .containsExactlyInAnyOrderElementsOf(java.util.Arrays.stream(PolicyKey.values())
                        .filter(PolicyKey::mandatory)
                        .map(PolicyKey::key)
                        .toList());
    }

    @Test
    void aKeyWithARequiredLevelIsUnresolvedWhileThatLevelIsSilent() {
        EffectivePolicy policy = PolicyResolution.resolve(List.of(said(Level.TENANT, PolicyKey.PLAYER_MFA, "true")));

        assertThat(policy.unresolved()).contains(PolicyKey.PLAYER_MFA.key());
        assertThat(policy.values()).doesNotContainKey(PolicyKey.PLAYER_MFA.key());
    }

    @Test
    void anOptionalPermissionThatNobodyStatesIsAbsentAndNotUnresolved() {
        EffectivePolicy policy = PolicyResolution.resolve(List.of());

        assertThat(policy.unresolved()).doesNotContain(PolicyKey.CASINO.key());
    }

    @Test
    void emptyIntersectionAndDisagreeingBindingsAreUnresolved() {
        EffectivePolicy policy = PolicyResolution.resolve(List.of(
                said(Level.PLATFORM, PolicyKey.SIGN_IN_METHODS, "google"),
                said(Level.TENANT, PolicyKey.SIGN_IN_METHODS, "local"),
                said(Level.JURISDICTION, PolicyKey.KYC_POLICY, "a"),
                new Statement(Level.JURISDICTION, "other", 1, PolicyKey.KYC_POLICY, "b")));

        assertThat(policy.unresolved()).contains(PolicyKey.SIGN_IN_METHODS.key(), PolicyKey.KYC_POLICY.key());
    }

    @Test
    void anyOrderAnswersTheSameAndALowerLevelOnlyRestricts() {
        Random random = new Random(1205);
        for (int round = 0; round < 1_000; round++) {
            List<Statement> upper = new ArrayList<>();
            for (PolicyKey key : PolicyKey.values()) {
                Level level = key.requiredLevel().orElse(Level.PLATFORM);
                upper.add(said(level, key, value(key, random)));
            }
            List<Statement> all = new ArrayList<>(upper);
            for (PolicyKey key : PolicyKey.values()) {
                if (key.levels().contains(Level.BOOK) && random.nextBoolean()) {
                    all.add(said(Level.BOOK, key, value(key, random)));
                }
            }
            EffectivePolicy before = PolicyResolution.resolve(upper);
            EffectivePolicy after = PolicyResolution.resolve(all);
            List<Statement> shuffled = new ArrayList<>(all);
            Collections.shuffle(shuffled, random);

            assertThat(PolicyResolution.resolve(shuffled)).isEqualTo(after);
            for (PolicyKey key : PolicyKey.values()) {
                String higher = before.values().get(key.key());
                String lower = after.values().get(key.key());
                // NEAREST is presentation: it replaces instead of restricting.
                if (higher != null && lower != null && key.combine() != Combine.NEAREST) {
                    assertThat(PolicyResolution.widens(key, lower, List.of(higher)))
                            .as(key.key() + " from " + higher + " to " + lower)
                            .isFalse();
                }
            }
        }
    }

    @Test
    void valuesAreCanonicalOrRefused() {
        assertThat(PolicyKey.SIGN_IN_METHODS.canonical("local,google,local")).isEqualTo("google,local");
        assertThatThrownBy(() -> PolicyKey.PLAYER_MFA.canonical("yes")).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> PolicyKey.IDLE_MINUTES.canonical("0")).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> PolicyKey.MINIMUM_ASSURANCE.canonical("AAL4")).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> PolicyKey.SIGN_IN_METHODS.canonical("google,")).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> PolicyKey.of("auth.invented")).isInstanceOf(Problem.class);
    }

    private static String value(PolicyKey key, Random random) {
        return switch (key.combine()) {
            case INTERSECT -> random.nextBoolean() ? "google,local" : random.nextBoolean() ? "google" : "local";
            case ANY_REQUIRES, ALL_PERMIT -> Boolean.toString(random.nextBoolean());
            case MINIMUM -> Integer.toString(1 + random.nextInt(2_000));
            case MAXIMUM -> "AAL" + (1 + random.nextInt(3));
            case NEAREST, BINDING -> "v" + random.nextInt(3);
        };
    }
}
