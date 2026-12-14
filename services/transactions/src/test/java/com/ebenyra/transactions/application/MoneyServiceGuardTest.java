package com.ebenyra.transactions.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.application.port.IntentDecisions;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.ProtectionGuard;
import com.ebenyra.transactions.application.port.Reservations;
import com.ebenyra.transactions.domain.AmountBounds;
import com.ebenyra.transactions.domain.ReservationExpiry;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The protection guard is mandatory: only an explicit permission admits a new money intent. */
class MoneyServiceGuardTest {

    private static final Actor ALLOWED_CALLER = new Actor() {
        @Override
        public String name() {
            return "caller";
        }

        @Override
        public boolean has(String permission) {
            return true;
        }
    };

    @Test
    void aGuardThatAnswersNothingAdmitsNothing() {
        MoneyOperations operations = mock(MoneyOperations.class);
        IntentDecisions decisions = mock(IntentDecisions.class);
        UnitOfWork transaction = mock(UnitOfWork.class);
        // An unstubbed guard answers null, as a faulty client could.
        MoneyService money = new MoneyService(
                operations,
                mock(Reservations.class),
                decisions,
                mock(ProtectionGuard.class),
                null,
                transaction,
                new AmountBounds(Map.of("XTS", "100.00")),
                new ReservationExpiry(Map.of(), 1),
                Duration.ofSeconds(10),
                mock(com.ebenyra.transactions.application.port.Quarantines.class));

        assertThatThrownBy(() -> money.deposit(
                        ALLOWED_CALLER,
                        new Scope(UUID.randomUUID(), UUID.randomUUID()),
                        "synthetic-key",
                        UUID.randomUUID(),
                        Money.parse("1.00", CurrencyUnit.XTS)))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    org.assertj.core.api.Assertions.assertThat(problem.code()).isEqualTo("GUARD_UNAVAILABLE");
                    org.assertj.core.api.Assertions.assertThat(problem.retryable())
                            .isTrue();
                });
        verify(transaction, never()).required(any());
        verify(decisions, never()).deny(any(), any(), any(), any(), any(), any());
        verify(operations, never()).insert(any(), any(), any());
    }
}
