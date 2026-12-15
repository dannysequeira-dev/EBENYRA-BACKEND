package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.core.policies.AmountBounds;
import com.ebenyra.transactions.domain.core.policies.OperationIdentity;
import com.ebenyra.transactions.domain.core.valueobjects.IntentDenial;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationExpiry;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import com.ebenyra.transactions.domain.core.valueobjects.SettlementTerms;
import com.ebenyra.transactions.domain.service.dto.MoneyPermissions;
import com.ebenyra.transactions.domain.service.dto.command.DecisionType;
import com.ebenyra.transactions.domain.service.dto.command.ReservationProduct;
import com.ebenyra.transactions.domain.service.dto.response.OperationView;
import com.ebenyra.transactions.domain.service.dto.response.PendingOperationView;
import com.ebenyra.transactions.domain.service.dto.response.RecordedOperationView;
import com.ebenyra.transactions.domain.service.dto.response.WalletObligations;
import com.ebenyra.transactions.domain.service.mappers.MoneyViews;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IntentDecisions;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.input.service.MoneyService;
import com.ebenyra.transactions.domain.service.ports.output.ProtectionGuard;
import com.ebenyra.transactions.domain.service.saga.SagaEngine;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Accepts monetary intents. Accepting persists the intent and, for a decision, moves the
 * reservation in the same transaction: that commit is the commit decision point of ADR-002.
 */
public class MoneyServiceImpl implements MoneyService, ExpiryCancellation {

    private final MoneyOperations operations;
    private final Reservations reservations;
    private final IntentDecisions decisions;
    private final ProtectionGuard guard;
    private final SagaEngine engine;
    private final UnitOfWork transaction;
    private final AmountBounds limits;
    private final ReservationExpiry expiry;
    private final Duration lease;
    private final Quarantines quarantines;

    public MoneyServiceImpl(
            MoneyOperations operations,
            Reservations reservations,
            IntentDecisions decisions,
            ProtectionGuard guard,
            SagaEngine engine,
            UnitOfWork transaction,
            AmountBounds limits,
            ReservationExpiry expiry,
            Duration lease,
            Quarantines quarantines) {
        this.operations = operations;
        this.reservations = reservations;
        this.decisions = decisions;
        this.guard = guard;
        this.engine = engine;
        this.transaction = transaction;
        this.limits = limits;
        this.expiry = expiry;
        this.lease = lease;
        this.quarantines = quarantines;
    }

    /** Keys the service issues for its own commands; a caller must not be able to occupy one. */
    private static final String EXPIRY_KEY_PREFIX = "reservation-expiry:";

    @Override
    public OperationView deposit(Actor caller, Scope scope, String key, UUID walletId, Money amount) {
        caller.require(MoneyPermissions.DEPOSIT);
        String hash = RequestHash.of("DEPOSIT", walletId, amount.currency().code(), amount.minorUnits());
        Optional<MoneyOperation> replay = replayOfCaller(scope, caller.name(), OperationType.DEPOSIT, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        Optional<MoneyOperation> raced = admit(scope, caller, OperationType.DEPOSIT, key, hash, walletId, amount);
        if (raced.isPresent()) {
            return view(raced.get());
        }
        MoneyOperation operation = draft(
                scope,
                caller.name(),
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
        return submit(AdmissionMode.INTAKE, operation, null, () -> {});
    }

    @Override
    public OperationView reserve(
            Actor caller, Scope scope, String key, UUID walletId, ReservationProduct requested, Money amount) {
        if (requested == null) {
            throw Problem.invalid("INVALID_REQUEST", "A product is required");
        }
        Product product = Product.valueOf(requested.name());
        caller.require(MoneyPermissions.reserve(product));
        String hash =
                RequestHash.of("RESERVE", walletId, product, amount.currency().code(), amount.minorUnits());
        Optional<MoneyOperation> replay = replayOfCaller(scope, caller.name(), OperationType.RESERVE, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        Optional<MoneyOperation> raced = admit(scope, caller, OperationType.RESERVE, key, hash, walletId, amount);
        if (raced.isPresent()) {
            return view(raced.get());
        }
        UUID reservationId = OperationIdentity.reservation(
                OperationIdentity.operation(scope, caller.name(), OperationType.RESERVE, key));
        MoneyOperation operation = draft(
                scope,
                caller.name(),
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
                AdmissionMode.INTAKE,
                operation,
                null,
                () -> reservations.create(
                        scope,
                        new Reservation(
                                reservationId,
                                caller.name(),
                                walletId,
                                product,
                                amount.currency(),
                                amount.minorUnits(),
                                ReservationState.RESERVE_PENDING,
                                0),
                        expiry.timeToLive().get(product)));
    }

    @Override
    public OperationView decide(
            Actor caller, Scope scope, String key, UUID reservationId, DecisionType decision, Money stated) {
        OperationType type = OperationType.valueOf(decision.name());
        Reservation reservation =
                reservations.find(scope, caller.name(), reservationId).orElseThrow(Problem::notFound);
        caller.require(MoneyPermissions.reserve(reservation.product()));
        reservation.requireAllows(type);
        SettlementTerms terms = reservation.terms(type, stated);
        Money capture = terms.capture();
        Money credit = terms.credit();
        Money loss = terms.loss();
        // The stated loss is hashed, so an altered retry conflicts instead of replaying.
        String hash = RequestHash.of(
                type,
                reservationId,
                reservation.currency().code(),
                capture.minorUnits(),
                credit.minorUnits(),
                loss.minorUnits());
        Optional<MoneyOperation> replay = replayOfCaller(scope, caller.name(), type, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        if (type == OperationType.FINALIZE_WIN) {
            // The gross return includes the returned stake. A return above the technical bound
            // leaves the reservation held and unsettled until the payout cap is decided (ADR-005).
            limits.check(credit);
        } else if (type == OperationType.FINALIZE_LOSS) {
            reservation.requireFullLoss(loss);
        }
        ReservationState target =
                type == OperationType.CANCEL ? ReservationState.RELEASE_PENDING : ReservationState.FINALIZE_PENDING;
        MoneyOperation operation = draft(
                scope,
                caller.name(),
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
        return submit(
                AdmissionMode.INTAKE,
                operation,
                new ReservationTransition(ReservationState.RESERVED, target),
                () -> {});
    }

    @Override
    public void expire(Scope scope, Reservation reservation) {
        long zero = 0;
        String hash = RequestHash.of(
                OperationType.CANCEL, reservation.id(), reservation.currency().code(), zero, zero, zero);
        MoneyOperation operation = draft(
                scope,
                reservation.caller(),
                OperationType.CANCEL,
                EXPIRY_KEY_PREFIX + reservation.id(),
                hash,
                reservation.walletId(),
                reservation.id(),
                null,
                null,
                reservation.product(),
                reservation.currency(),
                reservation.amountMinor(),
                zero,
                zero);
        submit(
                AdmissionMode.REGULAR,
                operation,
                new ReservationTransition(ReservationState.RESERVED, ReservationState.RELEASE_PENDING),
                () -> {},
                "Reservation expired");
    }

    @Override
    public OperationView reverse(Actor caller, Scope scope, String key, UUID originalId, String reason) {
        caller.require(MoneyPermissions.REVERSE);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw Problem.invalid("REASON_REQUIRED", "A reversal needs a reason of up to 500 characters");
        }
        MoneyOperation original =
                operations.findOwned(scope, caller.name(), originalId).orElseThrow(Problem::notFound);
        boolean reversible = original.status() == OperationStatus.SUCCEEDED
                && (original.type() == OperationType.FINALIZE_WIN || original.type() == OperationType.FINALIZE_LOSS);
        if (!reversible) {
            throw Problem.conflict("NOT_REVERSIBLE", "Only a completed casino settlement can be reversed");
        }
        String hash = RequestHash.of("REVERSE", originalId, reason);
        Optional<MoneyOperation> replay = replayOfCaller(scope, caller.name(), OperationType.REVERSE, key, hash);
        if (replay.isPresent()) {
            return view(replay.get());
        }
        ReservationState settled = original.type() == OperationType.FINALIZE_WIN
                ? ReservationState.SETTLED_WIN
                : ReservationState.SETTLED_LOSS;
        MoneyOperation operation = draft(
                scope,
                caller.name(),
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
        return submit(
                AdmissionMode.INTAKE,
                operation,
                new ReservationTransition(settled, ReservationState.REVERSAL_PENDING),
                () -> {},
                reason);
    }

    @Override
    public OperationView get(Actor caller, Scope scope, UUID operationId) {
        caller.require(MoneyPermissions.READ);
        return view(operations.findOwned(scope, caller.name(), operationId).orElseThrow(Problem::notFound));
    }

    @Override
    public List<PendingOperationView> inFlight(Scope scope, UUID walletId) {
        return operations.pendingOperations(scope, walletId).stream()
                .map(MoneyViews::of)
                .toList();
    }

    @Override
    public List<RecordedOperationView> recordedOperations(Scope scope, UUID walletId) {
        return operations.recordedOperations(scope, walletId).stream()
                .map(MoneyViews::of)
                .toList();
    }

    @Override
    public List<UUID> walletsWithOperations(Scope scope, UUID after, int limit) {
        return operations.walletsWithOperations(scope, after, limit);
    }

    @Override
    public WalletObligations obligations(Scope scope, UUID walletId) {
        return new WalletObligations(
                reservations.ofWallet(scope, walletId).stream()
                        .map(reservation -> new WalletObligations.Obligation(
                                reservation.id(),
                                reservation.state().name(),
                                reservation.stake().toAmountString()))
                        .toList(),
                operations.reversalIds(scope, walletId));
    }

    /**
     * Applies the bound and the mandatory guard to a new intent. Empty when it is admitted. A final
     * denial is persisted as the verdict of the key; if the key was already decided, that earlier
     * verdict is returned instead. A retryable failure is not a verdict and is not persisted. An
     * admission is never remembered: every attempt that may create the operation is checked again.
     */
    private Optional<MoneyOperation> admit(
            Scope scope, Actor caller, OperationType type, String key, String hash, UUID walletId, Money amount) {
        try {
            limits.check(amount);
            requirePermission(guard.check(scope, walletId, type, amount));
            return Optional.empty();
        } catch (Problem denied) {
            if (!denied.retryable()
                    && transaction.admittedCall(
                            AdmissionMode.INTAKE,
                            () -> decisions.deny(scope, caller.name(), type, key, hash, denied))) {
                throw denied;
            }
            Optional<MoneyOperation> accepted = replay(scope, caller.name(), type, key, hash);
            if (accepted.isEmpty()) {
                throw denied;
            }
            return accepted;
        }
    }

    /** Fails closed: only an explicit permission admits an intent. No answer is not a permission. */
    private static void requirePermission(ProtectionGuard.Verdict verdict) {
        switch (verdict) {
            case ProtectionGuard.Verdict.Allowed allowed -> {}
            case ProtectionGuard.Verdict.Refused refused ->
                throw new Problem(refused.kind(), refused.code(), refused.message(), refused.retryable());
            case null ->
                throw new Problem(
                        ErrorKind.UNAVAILABLE, "GUARD_UNAVAILABLE", "Protection services gave no answer", true);
        }
    }

    /** Entry check of a key chosen by a caller. */
    private Optional<MoneyOperation> replayOfCaller(
            Scope scope, String caller, OperationType type, String key, String hash) {
        if (key != null && key.startsWith(EXPIRY_KEY_PREFIX)) {
            throw Problem.invalid("INVALID_IDEMPOTENCY_KEY", "The key prefix is reserved");
        }
        return replay(scope, caller, type, key, hash);
    }

    private Optional<MoneyOperation> replay(Scope scope, String caller, OperationType type, String key, String hash) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{8,128}")) {
            throw Problem.invalid("INVALID_IDEMPOTENCY_KEY", "A well-formed idempotency key is required");
        }
        Optional<MoneyOperation> existing = operations.findByKey(scope, caller, type, key);
        if (existing.isPresent()) {
            requireSamePayload(existing.get().payloadHash(), hash);
        } else if (type.guarded()) {
            Optional<IntentDenial> denial = decisions.findDenial(scope, caller, type, key);
            if (denial.isPresent()) {
                requireSamePayload(denial.get().payloadHash(), hash);
                throw denial.get().toProblem();
            }
        }
        return existing;
    }

    private static void requireSamePayload(String recorded, String presented) {
        if (!recorded.equals(presented)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The key was used with another payload");
        }
    }

    private OperationView submit(
            AdmissionMode mode, MoneyOperation operation, ReservationTransition decision, Runnable beforeInsert) {
        return submit(mode, operation, decision, beforeInsert, null);
    }

    private OperationView submit(
            AdmissionMode mode,
            MoneyOperation operation,
            ReservationTransition decision,
            Runnable beforeInsert,
            String reason) {
        boolean accepted = transaction.admitted(mode, status -> {
            // What a recovery isolated can only be completed by the intent recorded for it.
            for (Quarantine quarantine : quarantines.concerning(operation.id(), operation.reservationId())) {
                quarantine.requireAllows(operation);
            }
            if (decision != null && !reservations.move(operation.reservationId(), decision)) {
                status.rollbackOnly();
                return false;
            }
            if (operation.type().guarded() && !decisions.accept(operation)) {
                status.rollbackOnly();
                return false;
            }
            beforeInsert.run();
            if (!operations.insert(operation, reason, lease)) {
                status.rollbackOnly();
                return false;
            }
            return true;
        });
        // The remote steps start only after the commit.
        if (accepted) {
            engine.drive(operations.require(operation.id()));
            return view(operations.require(operation.id()));
        }
        // Either a concurrent duplicate of this command won, or a competing decision did.
        Optional<MoneyOperation> duplicate = replay(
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

    private Problem conflictFor(MoneyOperation operation) {
        ReservationState current = reservations
                .find(operation.scope(), operation.caller(), operation.reservationId())
                .orElseThrow(Problem::notFound)
                .state();
        if (current == ReservationState.RESERVE_PENDING) {
            return new Problem(
                    ErrorKind.CONFLICT, "RESERVATION_PENDING", "The reservation outcome is not yet known", true);
        }
        return Problem.conflict("RESERVATION_STATE", "The reservation is " + current);
    }

    private static MoneyOperation draft(
            Scope scope,
            String caller,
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
        return MoneyOperation.draft(
                OperationIdentity.operation(scope, caller, type, key),
                scope,
                caller,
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
                creditMinor);
    }

    private OperationView view(MoneyOperation operation) {
        ReservationState reservationState = operation.reservationId() == null
                ? null
                : reservations
                        .find(operation.scope(), operation.caller(), operation.reservationId())
                        .map(Reservation::state)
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
