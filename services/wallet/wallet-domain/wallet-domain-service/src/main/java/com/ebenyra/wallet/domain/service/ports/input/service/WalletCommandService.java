package com.ebenyra.wallet.domain.service.ports.input.service;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.command.CaptureAmounts;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import com.ebenyra.wallet.domain.service.dto.response.WalletView;
import java.util.UUID;

/**
 * The commands on spendability. Each effect command runs once per command key: the receipt is
 * claimed first, then the wallet is locked, which serializes concurrent spending of one wallet, and
 * only then does the wallet decide.
 *
 * <p>A denial is returned and recorded. A thrown problem rolls back and records nothing; S25 relies
 * on that difference to prove that a hold was refused (ADR-002).
 */
public interface WalletCommandService {

    WalletView open(Scope scope, UUID playerRef, CurrencyUnit currency);

    CommandResult hold(
            Scope scope,
            UUID walletId,
            String commandKey,
            UUID operationId,
            UUID holdId,
            Money amount,
            String intentHash,
            boolean reassertion);

    /**
     * States the amounts of a capture. A caller states them where it builds the command, so that bad amounts are
     * reported before anything stated after them. Refuses what the wallet refuses: a capture that is not positive and a
     * negative release or credit.
     */
    CaptureAmounts captureAmounts(Money capture, Money release, Money credit);

    CommandResult capture(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            CaptureAmounts amounts,
            String intentHash,
            boolean reassertion);

    CommandResult release(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            String intentHash,
            boolean reassertion);

    /**
     * Reserves the decision of a hold for an operation before it is journaled, so that no other
     * operation can end the hold afterwards. It moves no money.
     */
    CommandResult bind(
            Scope scope,
            UUID walletId,
            UUID holdId,
            String commandKey,
            UUID operationId,
            String intentHash,
            boolean reassertion);

    /** Adds funds that the Ledger has already journaled. */
    CommandResult credit(
            Scope scope,
            UUID walletId,
            String commandKey,
            UUID operationId,
            UUID journalId,
            Money amount,
            String intentHash,
            boolean reassertion);

    /** Idempotent in effect: freezing a frozen wallet keeps the first reason. */
    void freeze(Scope scope, UUID walletId, String statedReason);
}
