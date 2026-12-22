package com.ebenyra.transactions.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.transactions.domain.service.dto.command.DecisionType;
import com.ebenyra.transactions.domain.service.dto.command.ReservationProduct;
import com.ebenyra.transactions.domain.service.dto.response.OperationView;
import com.ebenyra.transactions.domain.service.ports.input.service.MoneyService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Money API for trusted backend callers (cashier and casino adapter). A pending outcome answers
 * 202 so that it cannot be mistaken for success.
 */
@RestController
@RequestMapping("/v1/money")
public class MoneyController {

    private final MoneyService money;

    public MoneyController(MoneyService money) {
        this.money = money;
    }

    public record DepositRequest(
            UUID tenantId, UUID bookId, String idempotencyKey, UUID walletId, String amount, String currency) {}

    public record ReserveRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            UUID walletId,
            ReservationProduct product,
            String amount,
            String currency) {}

    public record WinRequest(UUID tenantId, UUID bookId, String idempotencyKey, String grossReturn, String currency) {}

    public record LossRequest(UUID tenantId, UUID bookId, String idempotencyKey, String lossAmount, String currency) {}

    public record DecisionRequest(UUID tenantId, UUID bookId, String idempotencyKey) {}

    public record ReversalRequest(UUID tenantId, UUID bookId, String idempotencyKey, String reason) {}

    @PostMapping("/deposits")
    public ResponseEntity<OperationView> deposit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody DepositRequest request) {
        return respond(money.deposit(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                required(request.walletId()),
                amount(request.amount(), request.currency())));
    }

    @PostMapping("/reservations")
    public ResponseEntity<OperationView> reserve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody ReserveRequest request) {
        return respond(money.reserve(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                required(request.walletId()),
                request.product(),
                amount(request.amount(), request.currency())));
    }

    @PostMapping("/reservations/{reservationId}/win")
    public ResponseEntity<OperationView> win(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID reservationId,
            @RequestBody WinRequest request) {
        return respond(money.decide(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                reservationId,
                DecisionType.FINALIZE_WIN,
                amount(request.grossReturn(), request.currency())));
    }

    @PostMapping("/reservations/{reservationId}/loss")
    public ResponseEntity<OperationView> loss(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID reservationId,
            @RequestBody LossRequest request) {
        return respond(money.decide(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                reservationId,
                DecisionType.FINALIZE_LOSS,
                amount(request.lossAmount(), request.currency())));
    }

    @PostMapping("/reservations/{reservationId}/payout-confirmation")
    public ResponseEntity<OperationView> payout(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID reservationId,
            @RequestBody DecisionRequest request) {
        return decide(caller, reservationId, DecisionType.FINALIZE_PAYOUT, request);
    }

    @PostMapping("/reservations/{reservationId}/cancellation")
    public ResponseEntity<OperationView> cancel(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID reservationId,
            @RequestBody DecisionRequest request) {
        return decide(caller, reservationId, DecisionType.CANCEL, request);
    }

    @PostMapping("/operations/{operationId}/reversal")
    public ResponseEntity<OperationView> reverse(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID operationId,
            @RequestBody ReversalRequest request) {
        return respond(money.reverse(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                operationId,
                request.reason()));
    }

    /** The lookup that resolves an unknown outcome. */
    @GetMapping("/operations/{operationId}")
    public OperationView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID operationId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return money.get(caller, caller.scope(tenantId, bookId), operationId);
    }

    private ResponseEntity<OperationView> decide(
            Caller caller, UUID reservationId, DecisionType type, DecisionRequest request) {
        return respond(money.decide(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.idempotencyKey(),
                reservationId,
                type,
                null));
    }

    private static ResponseEntity<OperationView> respond(OperationView view) {
        HttpStatus status = view.outcomePending() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(view);
    }

    private static Money amount(String amount, String currency) {
        return Money.parse(amount, CurrencyUnit.of(currency));
    }

    private static UUID required(UUID value) {
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        return value;
    }
}
