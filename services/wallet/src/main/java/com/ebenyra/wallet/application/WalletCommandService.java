package com.ebenyra.wallet.application;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.OperationClaims;
import com.ebenyra.wallet.application.port.StoredReceipts;
import com.ebenyra.wallet.application.port.WalletEventPublisher;
import com.ebenyra.wallet.application.port.WalletRepository;
import com.ebenyra.wallet.domain.Amounts;
import com.ebenyra.wallet.domain.BalanceChange;
import com.ebenyra.wallet.domain.CaptureTerms;
import com.ebenyra.wallet.domain.Denial;
import com.ebenyra.wallet.domain.Hold;
import com.ebenyra.wallet.domain.HoldDecision;
import com.ebenyra.wallet.domain.OperationClaim;
import com.ebenyra.wallet.domain.Reason;
import com.ebenyra.wallet.domain.StatusChange;
import com.ebenyra.wallet.domain.Wallet;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The commands on spendability. Each effect command runs once per command key: the receipt is
 * claimed first, then the wallet is locked, which serializes concurrent spending of one wallet, and
 * only then does the wallet decide.
 *
 * <p>A denial is returned and recorded. A thrown problem rolls back and records nothing; S25 relies
 * on that difference to prove that a hold was refused (ADR-002).
 */
public class WalletCommandService {

    private final WalletRepository wallets;
    private final WalletEventPublisher events;
    private final IdempotentCommands commands;
    private final OperationClaims claims;
    private final StoredReceipts receipts;
    private final UnitOfWork transaction;
    private final Clock clock;

    public WalletCommandService(
            WalletRepository wallets,
            WalletEventPublisher events,
            IdempotentCommands commands,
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

    public WalletView open(Scope scope, UUID playerRef, CurrencyUnit currency) {
        return transaction.admittedCall(AdmissionMode.REGULAR, () -> {
            UUID id = wallets.openIfAbsent(scope, playerRef, currency);
            return WalletViews.of(wallets.find(scope, id).orElseThrow(Problem::notFound), clock);
        });
    }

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
                case HoldDecision.Denied denied -> CommandResult.denied(wallet, denied.reason());
                case HoldDecision.Placed placed -> apply(scope, placed.change());
            };
        });
    }

    public CommandResult capture(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            CaptureTerms terms,
            String intentHash,
            boolean reassertion) {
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

    /**
     * Reserves the decision of a hold for an operation before it is journaled, so that no other
     * operation can end the hold afterwards. It moves no money.
     */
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
                return CommandResult.denied(wallet, refusal.get());
            }
            wallets.decide(scope, holdId, operationId);
            return CommandResult.applied(wallet, null);
        });
    }

    /** Adds funds that the Ledger has already journaled. */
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
    public void freeze(Scope scope, UUID walletId, String statedReason) {
        Reason reason = new Reason(statedReason);
        transaction.admittedRun(AdmissionMode.FREEZE, () -> {
            StatusChange change = locked(scope, walletId).freeze(reason);
            wallets.save(change);
            events.publish(scope, change.after(), change.event());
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
            return commands.execute(scope, commandKey, hash, CommandResult.class, () -> {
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
        events.publish(scope, change.after(), change.event());
        return CommandResult.applied(change.after(), change.primaryMovement());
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
