package com.ebenyra.wallet.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import java.util.function.Supplier;

/**
 * Applies a Wallet command once per key and records its response (ADR-024). A replay with the same payload hash returns
 * the recorded response; another hash is a conflict. A returned refusal is recorded; a thrown failure records nothing.
 */
public interface RecordedCommands {

    /** Must be called inside a transaction. */
    CommandResult execute(Scope scope, String commandKey, String hash, Supplier<CommandResult> effect);
}
