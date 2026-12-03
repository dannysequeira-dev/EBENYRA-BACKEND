package com.ebenyra.transactions.adapter.in.web;

import com.ebenyra.platform.Caller;
import com.ebenyra.transactions.application.MoneyPermissions;
import com.ebenyra.transactions.application.MoneyService;
import com.ebenyra.transactions.application.WalletObligations;
import com.ebenyra.transactions.domain.PendingOperation;
import com.ebenyra.transactions.domain.RecordedOperation;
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

    /** {@code blockedOperationIds} is the subset of {@code operationIds} that does not advance. */
    public record InFlight(List<UUID> operationIds, List<UUID> blockedOperationIds) {
        public InFlight {
            operationIds = List.copyOf(operationIds);
            blockedOperationIds = List.copyOf(blockedOperationIds);
        }
    }

    @GetMapping("/v1/money/reconciliation/wallets/{walletId}/pending")
    public InFlight pending(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(MoneyPermissions.RECONCILE);
        var pending = money.inFlight(caller.scope(tenantId, bookId), walletId);
        return new InFlight(
                pending.stream().map(PendingOperation::operationId).toList(),
                pending.stream()
                        .filter(PendingOperation::blocked)
                        .map(PendingOperation::operationId)
                        .toList());
    }

    @GetMapping("/v1/money/reconciliation/wallets/{walletId}/obligations")
    public WalletObligations obligations(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(MoneyPermissions.RECONCILE);
        return money.obligations(caller.scope(tenantId, bookId), walletId);
    }

    public record RecordedOperations(List<RecordedOperation> operations) {
        public RecordedOperations {
            operations = List.copyOf(operations);
        }
    }

    /**
     * Every operation of the wallet with its fingerprint and recorded steps. Reconciliation compares
     * them with what the owners hold, so that a lost or contradicted record is found.
     */
    @GetMapping("/v1/money/reconciliation/wallets/{walletId}/operations")
    public RecordedOperations operations(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(MoneyPermissions.RECONCILE);
        return new RecordedOperations(money.recordedOperations(caller.scope(tenantId, bookId), walletId));
    }
}
