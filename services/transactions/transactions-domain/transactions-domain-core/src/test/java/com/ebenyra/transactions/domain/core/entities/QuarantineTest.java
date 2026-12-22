package com.ebenyra.transactions.domain.core.entities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a quarantine lets complete its subject, and what it refuses. */
class QuarantineTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final String INTENT = "a".repeat(64);

    private static MoneyOperation operation(UUID id, OperationType type, UUID reservation, String hash) {
        return MoneyOperation.draft(
                id,
                SCOPE,
                "caller",
                type,
                "key",
                hash,
                UUID.randomUUID(),
                reservation,
                UUID.randomUUID(),
                UUID.randomUUID(),
                Product.CASINO,
                CurrencyUnit.XTS,
                1000,
                0,
                0);
    }

    private static Quarantine of(Quarantine.Category category, UUID subject, UUID expected) {
        return new Quarantine("finding-1", UUID.randomUUID(), 3, category, subject, expected, INTENT);
    }

    @Test
    void aReservationUnderRecoveryRefusesAnotherDecisionThanTheRecordedOne() {
        UUID reservation = UUID.randomUUID();
        UUID recorded = UUID.randomUUID();
        Quarantine quarantine = of(Quarantine.Category.RESERVATION, reservation, recorded);

        for (OperationType type : new OperationType[] {
            OperationType.FINALIZE_WIN, OperationType.FINALIZE_LOSS, OperationType.FINALIZE_PAYOUT, OperationType.CANCEL
        }) {
            assertThatThrownBy(() -> quarantine.requireAllows(operation(UUID.randomUUID(), type, reservation, INTENT)))
                    .isInstanceOfSatisfying(
                            Problem.class,
                            problem -> assertThat(problem.code()).isEqualTo("RESERVATION_UNDER_RECOVERY"));
        }
        assertThatCode(() ->
                        quarantine.requireAllows(operation(recorded, OperationType.FINALIZE_WIN, reservation, INTENT)))
                .doesNotThrowAnyException();
    }

    @Test
    void aReservationUnderRecoveryStillTakesOtherReservationsAndNonDecisions() {
        UUID reservation = UUID.randomUUID();
        Quarantine quarantine = of(Quarantine.Category.RESERVATION, reservation, UUID.randomUUID());

        assertThatCode(() -> quarantine.requireAllows(
                        operation(UUID.randomUUID(), OperationType.FINALIZE_WIN, UUID.randomUUID(), INTENT)))
                .doesNotThrowAnyException();
        assertThatCode(() -> quarantine.requireAllows(
                        operation(UUID.randomUUID(), OperationType.DEPOSIT, reservation, INTENT)))
                .doesNotThrowAnyException();
    }

    @Test
    void anOperationUnderRecoveryRefusesTheSameIdentityWithAnotherIntent() {
        UUID id = UUID.randomUUID();
        for (Quarantine.Category category :
                new Quarantine.Category[] {Quarantine.Category.OPERATION, Quarantine.Category.LEGACY}) {
            Quarantine quarantine = of(category, id, id);

            assertThatThrownBy(() -> quarantine.requireAllows(
                            operation(id, OperationType.DEPOSIT, UUID.randomUUID(), "b".repeat(64))))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));
            assertThatCode(() ->
                            quarantine.requireAllows(operation(id, OperationType.DEPOSIT, UUID.randomUUID(), INTENT)))
                    .doesNotThrowAnyException();
        }
    }
}
