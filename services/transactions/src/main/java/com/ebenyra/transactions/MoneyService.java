package com.ebenyra.transactions;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Caller;
import com.ebenyra.platform.RequestHash;
import com.ebenyra.platform.Scope;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Accepts monetary intents. Accepting persists the intent and, for a decision, moves the
 * reservation in the same transaction: that commit is the commit decision point of ADR-002.
 */
@Service
public class MoneyService {

    private final OperationStore store;
    private final SagaEngine engine;
    private final TransactionTemplate transaction;
    private final ProtectionGuard guard;
    private final MoneyLimits limits;
    private final RecoveryProperties recovery;

    public MoneyService(
            OperationStore store,
            SagaEngine engine,
            TransactionTemplate transaction,
            ProtectionGuard guard,
            MoneyLimits limits,
            RecoveryProperties recovery) {
        this.store = store;
        this.engine = engine;
        this.transaction = transaction;
        this.guard = guard;
        this.limits = limits;
        this.recovery = recovery;
    }

    /** A reservation transition that must commit together with its operation. */
    private record Decision(ReservationState from, ReservationState to) {}

    public OperationView deposit(Caller caller, Scope scope, String key, UUID walletId, Money amount) {
        caller.require("money:deposit");
        String hash = RequestHash.of("DEPOSIT", walletId, amount.currency().code(), amount.minorUnits());
        Optional<Operation> replay = replay(scope, caller.name(), OperationType.DEPOSIT, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        limits.check(amount);
        Optional<Operation> raced = guard(scope, caller, OperationType.DEPOSIT, key, hash, walletId, amount);
        if (raced.isPresent()) {
            return view(raced.get());
        }
        Operation operation = draft(
                scope,
                caller,
                OperationType.DEPOSIT,
                key,
                hash,
                walletId,
                null,
                null,
                null,
                null,
                amount.currency(),
                amount.minorUnits(),
                0,
                0);
        return submit(operation, null, () -> {});
    }

    public OperationView reserve(Caller caller, Scope scope, String key, UUID walletId, Product product, Money amount) {
        if (product == null) {
            throw ApiException.invalid("INVALID_REQUEST", "A product is required");
        }
        caller.require(product.reservePermission());
        String hash =
                RequestHash.of("RESERVE", walletId, product, amount.currency().code(), amount.minorUnits());
        Optional<Operation> replay = replay(scope, caller.name(), OperationType.RESERVE, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        limits.check(amount);
        Optional<Operation> raced = guard(scope, caller, OperationType.RESERVE, key, hash, walletId, amount);
        if (raced.isPresent()) {
            return view(raced.get());
        }
        UUID reservationId = UUID.randomUUID();
        Operation operation = draft(
                scope,
                caller,
                OperationType.RESERVE,
                key,
                hash,
                walletId,
                reservationId,
                null,
                null,
                product,
                amount.currency(),
                amount.minorUnits(),
                0,
                0);
        return submit(
                operation,
                null,
                () -> store.createReservation(
                        scope,
                        new OperationStore.Reservation(
                                reservationId,
                                caller.name(),
                                walletId,
                                product,
                                amount.currency(),
                                amount.minorUnits(),
                                ReservationState.RESERVE_PENDING,
                                0)));
    }

    /**
     * Finalizes or cancels a reservation. {@code stated} is the gross return of a win, the loss of a
     * loss, and null for payout and cancel. It is not guarded: an existing obligation must remain
     * settleable after logout or exclusion.
     */
    public OperationView decide(
            Caller caller, Scope scope, String key, UUID reservationId, OperationType type, Money stated) {
        OperationStore.Reservation reservation =
                store.findReservation(scope, caller.name(), reservationId).orElseThrow(ApiException::notFound);
        caller.require(reservation.product().reservePermission());
        if (!reservation.product().allows(type)) {
            throw ApiException.invalid("PRODUCT_NOT_ALLOWED", "The product does not support this operation");
        }
        Money stake = Money.ofMinor(reservation.currency(), reservation.amountMinor());
        Money zero = Money.zero(reservation.currency());
        if (stated != null && !stated.currency().equals(reservation.currency())) {
            throw ApiException.conflict("CURRENCY_MISMATCH", "The reservation holds another currency");
        }
        Money capture = type == OperationType.CANCEL ? zero : stake;
        Money credit = type == OperationType.FINALIZE_WIN ? required(stated) : zero;
        Money loss = type == OperationType.FINALIZE_LOSS ? required(stated) : zero;
        // The stated loss is hashed, so an altered retry conflicts instead of replaying.
        String hash = RequestHash.of(
                type,
                reservationId,
                reservation.currency().code(),
                capture.minorUnits(),
                credit.minorUnits(),
                loss.minorUnits());
        Optional<Operation> replay = replay(scope, caller.name(), type, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        if (type == OperationType.FINALIZE_WIN) {
            // The gross return includes the returned stake. A return above the technical bound
            // leaves the reservation held and unsettled until the payout cap is decided (ADR-005).
            limits.check(credit);
        } else if (type == OperationType.FINALIZE_LOSS && !loss.equals(stake)) {
            throw ApiException.invalid("PARTIAL_LOSS_DISABLED", "A loss must equal the reserved stake");
        }
        ReservationState target =
                type == OperationType.CANCEL ? ReservationState.RELEASE_PENDING : ReservationState.FINALIZE_PENDING;
        Operation operation = draft(
                scope,
                caller,
                type,
                key,
                hash,
                reservation.walletId(),
                reservationId,
                null,
                null,
                reservation.product(),
                reservation.currency(),
                reservation.amountMinor(),
                capture.minorUnits(),
                credit.minorUnits());
        return submit(operation, new Decision(ReservationState.RESERVED, target), () -> {});
    }

    /** A linked compensating reversal of a casino settlement. Journals are never edited. */
    public OperationView reverse(Caller caller, Scope scope, String key, UUID originalId, String reason) {
        caller.require("money:reverse");
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw ApiException.invalid("REASON_REQUIRED", "A reversal needs a reason of up to 500 characters");
        }
        Operation original = store.findOwned(scope, caller.name(), originalId).orElseThrow(ApiException::notFound);
        boolean reversible = original.status() == OperationStatus.SUCCEEDED
                && (original.type() == OperationType.FINALIZE_WIN || original.type() == OperationType.FINALIZE_LOSS);
        if (!reversible) {
            throw ApiException.conflict("NOT_REVERSIBLE", "Only a completed casino settlement can be reversed");
        }
        String hash = RequestHash.of("REVERSE", originalId, reason);
        Optional<Operation> replay = replay(scope, caller.name(), OperationType.REVERSE, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        ReservationState settled = original.type() == OperationType.FINALIZE_WIN
                ? ReservationState.SETTLED_WIN
                : ReservationState.SETTLED_LOSS;
        Operation operation = draft(
                scope,
                caller,
                OperationType.REVERSE,
                key,
                hash,
                original.walletId(),
                original.reservationId(),
                originalId,
                original.journalId(),
                original.product(),
                original.currency(),
                original.amountMinor(),
                original.captureMinor(),
                original.creditMinor());
        return submit(operation, new Decision(settled, ReservationState.REVERSAL_PENDING), () -> {}, reason);
    }

    public OperationView get(Caller caller, Scope scope, UUID operationId) {
        caller.require("money:read");
        return view(store.findOwned(scope, caller.name(), operationId).orElseThrow(ApiException::notFound));
    }

    /** Empty when allowed. If denied after a duplicate was accepted, returns that operation. */
    private Optional<Operation> guard(
            Scope scope, Caller caller, OperationType type, String key, String hash, UUID walletId, Money amount) {
        try {
            guard.requireAllowed(scope, walletId, type, amount);
            return Optional.empty();
        } catch (ApiException denied) {
            Optional<Operation> accepted = replay(scope, caller.name(), type, key, hash);
            if (accepted.isEmpty()) {
                throw denied;
            }
            return accepted;
        }
    }

    private Optional<Operation> replay(Scope scope, String caller, OperationType type, String key, String hash) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw ApiException.invalid("INVALID_IDEMPOTENCY_KEY", "A well-formed idempotency key is required");
        }
        Optional<Operation> existing = store.findByKey(scope, caller, type, key);
        if (existing.isPresent() && !existing.get().payloadHash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_CONFLICT", "The key was used with another payload");
        }
        return existing;
    }

    private OperationView submit(Operation operation, Decision decision, Runnable beforeInsert) {
        return submit(operation, decision, beforeInsert, null);
    }

    private OperationView submit(Operation operation, Decision decision, Runnable beforeInsert, String reason) {
        Boolean accepted = transaction.execute(status -> {
            if (decision != null && !store.moveReservation(operation.reservationId(), decision.from(), decision.to())) {
                status.setRollbackOnly();
                return false;
            }
            beforeInsert.run();
            if (!store.insert(operation, reason, recovery.lease())) {
                status.setRollbackOnly();
                return false;
            }
            return true;
        });
        if (Boolean.TRUE.equals(accepted)) {
            engine.drive(store.require(operation.id()));
            return view(store.require(operation.id()));
        }
        // Either a concurrent duplicate of this command won, or a competing decision did.
        Optional<Operation> duplicate = replay(
                operation.scope(),
                operation.caller(),
                operation.type(),
                operation.idempotencyKey(),
                operation.payloadHash());
        if (duplicate.isPresent()) {
            return view(duplicate.get());
        }
        throw conflictFor(operation);
    }

    private ApiException conflictFor(Operation operation) {
        ReservationState current = store.findReservation(
                        operation.scope(), operation.caller(), operation.reservationId())
                .orElseThrow(ApiException::notFound)
                .state();
        if (current == ReservationState.RESERVE_PENDING) {
            return new ApiException(
                    HttpStatus.CONFLICT, "RESERVATION_PENDING", "The reservation outcome is not yet known", true);
        }
        return ApiException.conflict("RESERVATION_STATE", "The reservation is " + current);
    }

    private static Money required(Money amount) {
        if (amount == null) {
            throw ApiException.invalid("INVALID_AMOUNT", "An amount is required");
        }
        return amount;
    }

    private static Operation draft(
            Scope scope,
            Caller caller,
            OperationType type,
            String key,
            String hash,
            UUID walletId,
            UUID reservationId,
            UUID originalOperationId,
            UUID originalJournalId,
            Product product,
            CurrencyUnit currency,
            long amountMinor,
            long captureMinor,
            long creditMinor) {
        long net = type == OperationType.REVERSE ? Math.subtractExact(creditMinor, captureMinor) : 0;
        return new Operation(
                UUID.randomUUID(),
                scope,
                caller.name(),
                type,
                key,
                hash,
                walletId,
                reservationId,
                originalOperationId,
                originalJournalId,
                product,
                currency,
                amountMinor,
                captureMinor,
                creditMinor,
                null,
                SagaPlan.first(type, net),
                OperationStatus.PENDING,
                null,
                false,
                0,
                1);
    }

    private OperationView view(Operation operation) {
        ReservationState reservationState = operation.reservationId() == null
                ? null
                : store.findReservation(operation.scope(), operation.caller(), operation.reservationId())
                        .map(OperationStore.Reservation::state)
                        .orElse(null);
        return new OperationView(
                operation.id(),
                operation.type(),
                operation.status(),
                // Pending reasons are transient diagnostics, not outcomes.
                operation.status() == OperationStatus.REJECTED ? operation.statusReason() : null,
                operation.recoveryBlocked(),
                operation.walletId(),
                operation.reservationId(),
                reservationState,
                operation.amount().toAmountString(),
                operation.currency().code(),
                operation.journalId());
    }
}
