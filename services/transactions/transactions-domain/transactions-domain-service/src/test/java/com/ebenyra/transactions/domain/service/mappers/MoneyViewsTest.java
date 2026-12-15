package com.ebenyra.transactions.domain.service.mappers;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.dto.command.DecisionType;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.dto.command.ReservationProduct;
import com.ebenyra.transactions.domain.service.dto.response.OperationStatusView;
import com.ebenyra.transactions.domain.service.dto.response.OperationTypeView;
import com.ebenyra.transactions.domain.service.dto.response.ReservationStateView;
import com.ebenyra.transactions.domain.service.dto.response.StepView;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The views name operation types, statuses, steps and reservation states as the domain does, and the JSON of a view and
 * of a request is made of those names. The domain enums stay behind the boundary.
 */
class MoneyViewsTest {

    private static List<String> names(Enum<?>[] constants) {
        return Arrays.stream(constants).map(Enum::name).toList();
    }

    @Test
    void theViewsNameTheConstantsOfTheDomainInTheSameOrder() {
        assertThat(names(OperationTypeView.values())).isEqualTo(names(OperationType.values()));
        assertThat(names(OperationStatusView.values())).isEqualTo(names(OperationStatus.values()));
        assertThat(names(StepView.values())).isEqualTo(names(Step.values()));
        assertThat(names(ReservationStateView.values())).isEqualTo(names(ReservationState.values()));
    }

    @Test
    void theRequestEnumsNameTheConstantsOfTheDomainInTheSameOrder() {
        assertThat(names(ReservationProduct.values())).isEqualTo(names(Product.values()));
        assertThat(names(QuarantineFinding.Category.values())).isEqualTo(names(Quarantine.Category.values()));
        // Each decision is carried out as the operation type of the same name.
        assertThat(names(DecisionType.values()))
                .allMatch(name -> names(OperationType.values()).contains(name));
    }

    @Test
    void theReservePermissionIsNamedAsTheProductIsForEveryProduct() {
        for (Product product : Product.values()) {
            assertThat(MoneyPermissions.reserve(product.name())).isEqualTo("money:reserve:" + product.name());
        }
        assertThat(MoneyPermissions.reserve(ReservationProduct.CASINO.name())).isEqualTo("money:reserve:CASINO");
        assertThat(MoneyPermissions.reserve(ReservationProduct.CASHIER_WITHDRAWAL.name()))
                .isEqualTo("money:reserve:CASHIER_WITHDRAWAL");
    }
}
