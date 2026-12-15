package com.ebenyra.wallet.dataaccess.wallet.mappers;

import com.ebenyra.wallet.dataaccess.wallet.entities.ReceiptDocument;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;

/** Maps a command response to its stored document and back. */
public final class ReceiptDocumentMapper {

    private ReceiptDocumentMapper() {}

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
}
