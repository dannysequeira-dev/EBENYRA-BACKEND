package com.ebenyra.wallet.dataaccess.wallet.adapters;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.dataaccess.wallet.entities.ReceiptDocument;
import com.ebenyra.wallet.dataaccess.wallet.mappers.ReceiptDocumentMapper;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import com.ebenyra.wallet.domain.service.ports.dataaccess.RecordedCommands;
import java.util.function.Supplier;

/** Records the response of a command as a {@link ReceiptDocument} through the shared idempotent execution. */
public class ReceiptRecordedCommands implements RecordedCommands {

    private final IdempotentCommands commands;

    public ReceiptRecordedCommands(IdempotentCommands commands) {
        this.commands = commands;
    }

    @Override
    public CommandResult execute(Scope scope, String commandKey, String hash, Supplier<CommandResult> effect) {
        return ReceiptDocumentMapper.response(commands.execute(
                scope, commandKey, hash, ReceiptDocument.class, () -> ReceiptDocumentMapper.document(effect.get())));
    }
}
