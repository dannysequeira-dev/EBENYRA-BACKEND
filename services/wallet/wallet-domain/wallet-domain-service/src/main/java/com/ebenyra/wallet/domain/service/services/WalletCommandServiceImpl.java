package com.ebenyra.wallet.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.core.entities.BalanceChange;
import com.ebenyra.wallet.domain.core.entities.Hold;
import com.ebenyra.wallet.domain.core.entities.HoldDecision;
import com.ebenyra.wallet.domain.core.entities.StatusChange;
import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.policies.Amounts;
import com.ebenyra.wallet.domain.core.valueobjects.CaptureTerms;
import com.ebenyra.wallet.domain.core.valueobjects.Denial;
import com.ebenyra.wallet.domain.core.valueobjects.OperationClaim;
import com.ebenyra.wallet.domain.core.valueobjects.Reason;
import com.ebenyra.wallet.domain.service.dto.command.CaptureAmounts;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import com.ebenyra.wallet.domain.service.dto.response.WalletView;
import com.ebenyra.wallet.domain.service.mappers.CommandResults;
import com.ebenyra.wallet.domain.service.mappers.WalletMessages;
import com.ebenyra.wallet.domain.service.mappers.WalletViews;
import com.ebenyra.wallet.domain.service.ports.dataaccess.OperationClaims;
import com.ebenyra.wallet.domain.service.ports.dataaccess.RecordedCommands;
import com.ebenyra.wallet.domain.service.ports.dataaccess.StoredReceipts;
import com.ebenyra.wallet.domain.service.ports.dataaccess.WalletRepository;
import com.ebenyra.wallet.domain.service.ports.input.service.WalletCommandService;
import com.ebenyra.wallet.domain.service.ports.output.WalletEventPublisher;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** See {@link WalletCommandService}. */
public class WalletCommandServiceImpl implements WalletCommandService {

    private final WalletRepository wallets;
    private final WalletEventPublisher events;
    private final RecordedCommands commands;
    private final OperationClaims claims;
    private final StoredReceipts receipts;
    private final UnitOfWork transaction;
    private final Clock clock;

    public WalletCommandServiceImpl(
            WalletRepository wallets,
            WalletEventPublisher events,
            RecordedCommands commands,
            OperationClaims claims,
            StoredReceipts receipts,
            UnitOfWork transaction,
            Clock clock) {
        this.wallets = wallets;
        this.events = events;
        this.commands = commands;
        this.claims = claims;
        this.receipts = receipts;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Override
    public WalletView open(Scope scope, UUID playerRef, CurrencyUnit currency) {
        return transaction.admittedCall(AdmissionMode.REGULAR, () -> {
            UUID id = wallets.openIfAbsent(scope, playerRef, currency);
            return WalletViews.of(wallets.find(scope, id).orElseThrow(Problem::notFound), clock);
        });
    }

    @Override
    public CommandResult hold(
            Scope scope,
            UUID walletId,
            String commandKey,
            UUID operationId,
            UUID holdId,
            Money amount,
            String intentHash,
            boolean reassertion) {
        Amounts.requirePositive(amount);
        String hash = RequestHash.of(
                "hold", walletId, operationId, holdId, amount.currency().code(), amount.minorUnits());
        return once(scope, commandKey, hash, operationId, intentHash, mode(reassertion), () -> {
            Wallet wallet = locked(scope, walletId, amount.currency());
            return switch (wallet.hold(holdId, amount, operationId)) {
                case HoldDecision.Denied denied -> CommandResults.denied(wallet, denied.reason());
                case HoldDecision.Placed placed -> apply(scope, placed.change());
            };
        });
    }

    @Override
    public CaptureAmounts captureAmounts(Money capture, Money release, Money credit) {
        // The terms are the rule; nothing of them is kept.
        new CaptureTerms(capture, release, credit);
        return new CaptureAmounts(capture, release, credit);
    }

    @Override
    public CommandResult capture(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            CaptureAmounts amounts,
            String intentHash,
            boolean reassertion) {
        CaptureTerms terms = new CaptureTerms(amounts.capture(), amounts.release(), amounts.credit());
        String hash = RequestHash.of(
                "capture",
                walletId,
                holdId,
                operationId,
                journalId,
                terms.capture().currency().code(),
                terms.capture().minorUnits(),
                terms.release().minorUnits(),
                terms.credit().minorUnits());
        return once(scope, commandKey, hash, operationId, intentHash, mode(reassertion), () -> {
            Wallet wallet = locked(scope, walletId, terms.capture().currency());
            Hold hold = activeHold(scope, wallet, holdId);
            return apply(scope, wallet.capture(hold, terms, operationId, journalId));
        });
    }

    @Override
    public CommandResult release(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            String intentHash,
            boolean reassertion) {
        String hash = RequestHash.of("release", walletId, holdId, operationId);
        return once(scope, commandKey, hash, operationId, intentHash, mode(reassertion), () -> {
            Wallet wallet = locked(scope, walletId);
            Hold hold = activeHold(scope, wallet, holdId);
            return apply(scope, wallet.release(hold, operationId));
        });
    }

    @Override
    public CommandResult bind(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            String intentHash,
            boolean reassertion) {
        String hash = RequestHash.of("bind", walletId, holdId, operationId);
        return once(scope, commandKey, hash, operationId, intentHash, mode(reassertion), () -> {
            Wallet wallet = locked(scope, walletId);
            Hold hold = wallets.findHold(scope, wallet, holdId).orElseThrow(Problem::notFound);
            Optional<Denial> refusal = wallet.bind(hold, operationId);
            if (refusal.isPresent()) {
                // Recorded, so that the caller gets the same answer however often it asks.
                return CommandResults.denied(wallet, refusal.get());
            }
            wallets.decide(scope, holdId, operationId);
            return CommandResults.applied(wallet, null);
        });
    }

    @Override
    public CommandResult credit(
            Scope scope,
            UUID walletId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            Money amount,
            String intentHash,
            boolean reassertion) {
        Amounts.requirePositive(amount);
        String hash = RequestHash.of(
                "credit", walletId, operationId, journalId, amount.currency().code(), amount.minorUnits());
        return once(scope, commandKey, hash, operationId, intentHash, mode(reassertion), () -> {
            Wallet wallet = locked(scope, walletId, amount.currency());
            return apply(scope, wallet.credit(amount, operationId, journalId));
        });
    }

    /** Idempotent in effect; see {@link Wallet#freeze}. */
    @Override
    public void freeze(Scope scope, UUID walletId, String statedReason) {
        Reason reason = new Reason(statedReason);
        transaction.admittedRun(AdmissionMode.FREEZE, () -> {
            StatusChange change = locked(scope, walletId).freeze(reason);
            wallets.save(change);
            events.publish(scope, WalletMessages.of(change.after(), change.event()));
        });
    }

    /**
     * The claim, the receipt and the effect commit together. The claim comes first: an operation
     * applied for one intent must not replay a receipt for another.
     */
    private CommandResult once(
            Scope scope,
            String commandKey,
            String hash,
            UUID operationId,
            String intentHash,
            AdmissionMode mode,
            Supplier<CommandResult> effect) {
        OperationClaim claim = new OperationClaim(intentHash);
        return transaction.admittedCall(mode, () -> {
            claim.requireSameIntent(claims.claim(scope, operationId, claim.intentHash()));
            return commands.execute(scope, commandKey, hash, () -> {
                receipts.identify(scope, commandKey, operationId, claim.intentHash());
                return deferred(mode, effect.get());
            });
        });
    }

    /**
     * A reassertion that the Wallet would deny is not recorded: a stored denial would answer every later
     * attempt of the same command, however much the wallet has changed since. The transaction rolls
     * back, so that neither the claim nor the receipt remains, and the caller escalates it.
     */
    private static AdmissionMode mode(boolean reassertion) {
        return reassertion ? AdmissionMode.REASSERT : AdmissionMode.REGULAR;
    }

    private static CommandResult deferred(AdmissionMode mode, CommandResult result) {
        if (mode == AdmissionMode.REASSERT && result.status() == CommandResult.Status.DENIED) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "REASSERT_DEFERRED",
                    "The reasserted effect is denied: " + result.reason(),
                    true);
        }
        return result;
    }

    private CommandResult apply(Scope scope, BalanceChange change) {
        if (!wallets.save(scope, change)) {
            throw Problem.conflict("HOLD_EXISTS", "The hold identifier is already used");
        }
        events.publish(scope, WalletMessages.of(change.after(), change.event()));
        return CommandResults.applied(change.after(), change.primaryMovement());
    }

    private Wallet locked(Scope scope, UUID walletId) {
        return wallets.lock(scope, walletId).orElseThrow(Problem::notFound);
    }

    private Wallet locked(Scope scope, UUID walletId, CurrencyUnit expected) {
        Wallet wallet = locked(scope, walletId);
        wallet.requireCurrency(expected);
        return wallet;
    }

    private Hold activeHold(Scope scope, Wallet wallet, UUID holdId) {
        Hold hold = wallets.findHold(scope, wallet, holdId).orElseThrow(Problem::notFound);
        hold.requireActive();
        return hold;
    }
}
