package com.ebenyra.transactions.domain.core.policies;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Identities are part of what a restore relies on, so their derivation must never drift. */
class OperationIdentityTest {

    private static final Scope SCOPE = new Scope(new UUID(1, 2), new UUID(3, 4));

    private static UUID identity(Scope scope, String caller, OperationType type, String key) {
        return OperationIdentity.operation(scope, caller, type, key);
    }

    @Test
    void theSameRequestAlwaysHasTheSameIdentityAndAnyOtherRequestAnother() {
        UUID first = identity(SCOPE, "cashier", OperationType.DEPOSIT, "key-00000001");

        assertThat(identity(SCOPE, "cashier", OperationType.DEPOSIT, "key-00000001"))
                .isEqualTo(first);
        assertThat(List.of(
                        identity(
                                new Scope(new UUID(9, 2), new UUID(3, 4)),
                                "cashier",
                                OperationType.DEPOSIT,
                                "key-00000001"),
                        identity(
                                new Scope(new UUID(1, 2), new UUID(9, 4)),
                                "cashier",
                                OperationType.DEPOSIT,
                                "key-00000001"),
                        identity(SCOPE, "casino", OperationType.DEPOSIT, "key-00000001"),
                        identity(SCOPE, "cashier", OperationType.RESERVE, "key-00000001"),
                        identity(SCOPE, "cashier", OperationType.DEPOSIT, "key-00000002"),
                        OperationIdentity.reservation(first)))
                .doesNotContain(first)
                .doesNotHaveDuplicates();
    }

    @Test
    void fieldsCannotBeShiftedIntoOneAnother() {
        assertThat(DerivedId.of("purpose", "ab", "c")).isNotEqualTo(DerivedId.of("purpose", "a", "bc"));
        assertThat(DerivedId.of("purpose", "a", null)).isNotEqualTo(DerivedId.of("purpose", "a", "-"));
        assertThat(DerivedId.of("purpose/1", "a")).isNotEqualTo(DerivedId.of("purpose/2", "a"));
    }

    @Test
    void aDerivedIdentifierIsAVersion8Uuid() {
        UUID id = DerivedId.of("purpose", "a");

        assertThat(id.version()).isEqualTo(8);
        assertThat(id.variant()).isEqualTo(2);
    }
}
