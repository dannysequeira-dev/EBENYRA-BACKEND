package com.ebenyra.wallet.domain.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.service.dto.command.CaptureAmounts;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletCommandService;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** The amounts of a capture are refused when they are stated, where the caller builds the command. */
class WalletCommandServiceCaptureAmountsTest {

    private static final CurrencyUnit XTS = CurrencyUnit.XTS;

    // Stating amounts touches no collaborator.
    private final WalletCommandService service =
            new WalletCommandServiceImpl(null, null, null, null, null, null, Clock.systemUTC());

    private static Money xts(String amount) {
        return Money.parse(amount, XTS);
    }

    @Test
    void validAmountsAreStatedAsGiven() {
        CaptureAmounts amounts = service.captureAmounts(xts("60.00"), xts("40.00"), xts("0.00"));

        assertThat(amounts).isEqualTo(new CaptureAmounts(xts("60.00"), xts("40.00"), xts("0.00")));
    }

    @Test
    void aCaptureThatIsNotPositiveIsRefusedBeforeAnyNegativeAmount() {
        assertThatThrownBy(() -> service.captureAmounts(xts("0.00"), xts("-1.00"), xts("0.00")))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("INVALID_AMOUNT");
                    assertThat(problem.getMessage()).isEqualTo("The amount must be positive");
                });
    }

    @Test
    void aNegativeReleaseOrCreditIsRefused() {
        assertThatThrownBy(() -> service.captureAmounts(xts("1.00"), xts("-0.01"), xts("0.00")))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("INVALID_AMOUNT");
                    assertThat(problem.getMessage()).isEqualTo("Amounts must not be negative");
                });
        assertThatThrownBy(() -> service.captureAmounts(xts("1.00"), xts("0.00"), xts("-0.01")))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("INVALID_AMOUNT");
                    assertThat(problem.getMessage()).isEqualTo("Amounts must not be negative");
                });
    }
}
