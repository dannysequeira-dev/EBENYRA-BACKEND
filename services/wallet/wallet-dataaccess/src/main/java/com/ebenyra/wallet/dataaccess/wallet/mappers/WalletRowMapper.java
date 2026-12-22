package com.ebenyra.wallet.dataaccess.wallet.mappers;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.dataaccess.wallet.entities.FundHoldRow;
import com.ebenyra.wallet.dataaccess.wallet.entities.HoldEndRow;
import com.ebenyra.wallet.dataaccess.wallet.entities.UnfreezeRequestRow;
import com.ebenyra.wallet.dataaccess.wallet.entities.WalletAccountRow;
import com.ebenyra.wallet.dataaccess.wallet.entities.WalletMovementRow;
import com.ebenyra.wallet.domain.core.entities.Hold;
import com.ebenyra.wallet.domain.core.entities.Movement;
import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.valueobjects.Balance;
import com.ebenyra.wallet.domain.core.valueobjects.HoldEnd;
import com.ebenyra.wallet.domain.core.valueobjects.HoldState;
import com.ebenyra.wallet.domain.core.valueobjects.MovementKind;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseRequest;
import com.ebenyra.wallet.domain.core.valueobjects.WalletStatus;

/** Rows to domain types and back. Amounts are stored in minor units, enum constants by their names. */
public final class WalletRowMapper {

    private WalletRowMapper() {}

    public static Wallet toDomain(WalletAccountRow row) {
        CurrencyUnit currency = CurrencyUnit.of(row.currency());
        return Wallet.stored(
                row.id(),
                row.playerRef(),
                new Balance(Money.ofMinor(currency, row.availableMinor()), Money.ofMinor(currency, row.heldMinor())),
                WalletStatus.valueOf(row.status()),
                row.frozenReason(),
                row.freezeSequence(),
                row.version());
    }

    public static Hold toDomain(FundHoldRow row, CurrencyUnit currency) {
        return new Hold(
                row.holdId(),
                row.walletId(),
                Money.ofMinor(currency, row.amountMinor()),
                HoldState.valueOf(row.state()),
                row.decidedBy());
    }

    public static Movement toDomain(WalletMovementRow row, CurrencyUnit currency) {
        return new Movement(
                row.id(),
                MovementKind.valueOf(row.kind()),
                Money.ofMinor(currency, row.amountMinor()),
                row.holdId(),
                row.operationId(),
                row.journalId());
    }

    public static ReleaseRequest toDomain(UnfreezeRequestRow row) {
        return new ReleaseRequest(row.id(), row.freezeSequence(), row.requestedBy());
    }

    public static WalletAccountRow toRow(Wallet wallet) {
        return new WalletAccountRow(
                wallet.id(),
                wallet.playerRef(),
                wallet.currency().code(),
                wallet.balance().available().minorUnits(),
                wallet.balance().held().minorUnits(),
                wallet.status().name(),
                wallet.frozenReason(),
                wallet.freezeSequence(),
                wallet.version());
    }

    public static FundHoldRow toRow(Hold hold) {
        return new FundHoldRow(
                hold.id(),
                hold.walletId(),
                hold.amount().minorUnits(),
                hold.state().name(),
                hold.decidedBy());
    }

    public static HoldEndRow toRow(HoldEnd end) {
        return new HoldEndRow(
                end.holdId(),
                end.state().name(),
                end.captured().minorUnits(),
                end.released().minorUnits(),
                end.operationId());
    }

    public static WalletMovementRow toRow(Movement movement) {
        return new WalletMovementRow(
                movement.id(),
                movement.kind().name(),
                movement.amount().minorUnits(),
                movement.holdId(),
                movement.operationId(),
                movement.journalId());
    }

    public static UnfreezeRequestRow toRow(ReleaseRequest request) {
        return new UnfreezeRequestRow(request.id(), request.freezeSequence(), request.requestedBy());
    }
}
