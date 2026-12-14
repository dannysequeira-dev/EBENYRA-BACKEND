package com.ebenyra.wallet.domain.service.mappers;

import com.ebenyra.wallet.domain.core.entities.Wallet;
import com.ebenyra.wallet.domain.core.valueobjects.Denial;
import com.ebenyra.wallet.domain.service.dto.receipt.ReceiptDocument;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import com.ebenyra.wallet.domain.service.ports.dataaccess.StoredReceipts;
import java.util.UUID;

/** Builds the receipt of a command. */
public final class CommandResults {

    private CommandResults() {}

    public static CommandResult applied(Wallet wallet, UUID movementId) {
        return of(CommandResult.Status.APPLIED, null, wallet, movementId);
    }

    public static CommandResult denied(Wallet wallet, Denial reason) {
        return of(CommandResult.Status.DENIED, reason.name(), wallet, null);
    }

    /** The document to store for a response. */
    public static ReceiptDocument document(CommandResult result) {
        return new ReceiptDocument(
                ReceiptDocument.Status.valueOf(result.status().name()),
                result.reason(),
                result.walletId(),
                result.movementId(),
                result.available(),
                result.held(),
                result.currency(),
                result.walletVersion());
    }

    /** The response that a stored document answers. */
    public static CommandResult response(ReceiptDocument document) {
        return new CommandResult(
                CommandResult.Status.valueOf(document.status().name()),
                document.reason(),
                document.walletId(),
                document.movementId(),
                document.available(),
                document.held(),
                document.currency(),
                document.walletVersion());
    }

    /** The receipt as it was recorded. */
    public static CommandResult recorded(StoredReceipts.Stored stored) {
        return new CommandResult(
                CommandResult.Status.valueOf(stored.status()),
                stored.reason(),
                stored.walletId(),
                stored.movementId(),
                stored.available(),
                stored.held(),
                stored.currency(),
                stored.walletVersion());
    }

    private static CommandResult of(CommandResult.Status status, String reason, Wallet wallet, UUID movementId) {
        return new CommandResult(
                status,
                reason,
                wallet.id(),
                movementId,
                wallet.balance().available().toAmountString(),
                wallet.balance().held().toAmountString(),
                wallet.currency().code(),
                wallet.version());
    }
}
