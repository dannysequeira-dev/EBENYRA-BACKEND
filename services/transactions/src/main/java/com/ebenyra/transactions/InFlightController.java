package com.ebenyra.transactions;

import com.ebenyra.platform.Caller;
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

    private final OperationStore store;

    public InFlightController(OperationStore store) {
        this.store = store;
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
        caller.require("money:reconcile");
        return new InFlight(store.pendingOperationIds(caller.scope(tenantId, bookId), walletId));
    }
}
