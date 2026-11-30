package com.ebenyra.transactions.adapter.in.web;

import com.ebenyra.platform.Caller;
import com.ebenyra.transactions.application.MoneyPermissions;
import com.ebenyra.transactions.application.MoneyService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lets reconciliation distinguish work in progress from drift. Read only. */
@RestController
public class InFlightController {

    private final MoneyService money;

    public InFlightController(MoneyService money) {
        this.money = money;
    }

    public record InFlight(List<UUID> operationIds) {
        public InFlight {
            operationIds = List.copyOf(operationIds);
        }
    }

    @GetMapping("/v1/money/reconciliation/wallets/{walletId}/pending")
    public InFlight pending(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(MoneyPermissions.RECONCILE);
        return new InFlight(money.inFlight(caller.scope(tenantId, bookId), walletId));
    }
}
