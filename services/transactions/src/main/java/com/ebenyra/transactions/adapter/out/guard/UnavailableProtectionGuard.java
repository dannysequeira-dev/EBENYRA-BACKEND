package com.ebenyra.transactions.adapter.out.guard;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.application.port.ProtectionGuard;
import com.ebenyra.transactions.domain.OperationType;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The shipped guard denies. S04 and S05 do not exist yet, so this artifact refuses every new money
 * intent. Replace this bean only with a client of the real protective services; there is
 * deliberately no configuration switch that allows traffic.
 */
@Component("unavailableProtectionGuard")
public class UnavailableProtectionGuard implements ProtectionGuard {

    @Override
    public Verdict check(Scope scope, UUID walletId, OperationType type, Money amount) {
        return new Verdict.Refused(
                ErrorKind.UNAVAILABLE,
                "GUARD_UNAVAILABLE",
                "Protection services are unavailable; new money intents are refused",
                true);
    }
}
