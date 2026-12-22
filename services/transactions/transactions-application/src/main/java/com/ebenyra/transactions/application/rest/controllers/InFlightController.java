package com.ebenyra.transactions.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.transactions.domain.service.dto.response.PendingOperationView;
import com.ebenyra.transactions.domain.service.dto.response.RecordedOperationView;
import com.ebenyra.transactions.domain.service.dto.response.WalletObligations;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import com.ebenyra.transactions.domain.service.ports.input.service.MoneyService;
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

    public record Wallets(List<UUID> walletIds) {
        public Wallets {
            walletIds = List.copyOf(walletIds);
        }
    }

    /** Every wallet that Transactions records an operation for, so that a recovery run cannot overlook one. */
    @GetMapping("/v1/money/reconciliation/wallets")
    public Wallets wallets(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "100") int limit) {
        caller.require(MoneyPermissions.RECONCILE);
        if (limit < 1 || limit > 500) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return new Wallets(money.walletsWithOperations(caller.scope(tenantId, bookId), after, limit));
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
                pending.stream().map(PendingOperationView::operationId).toList(),
                pending.stream()
                        .filter(PendingOperationView::blocked)
                        .map(PendingOperationView::operationId)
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

    public record RecordedOperations(List<RecordedOperationView> operations) {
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
