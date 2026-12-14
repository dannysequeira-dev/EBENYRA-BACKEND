package com.ebenyra.common.application.ports;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.function.Supplier;

/**
 * Applies a command once per key. A replay with the same payload hash returns the recorded result; a
 * different hash is a conflict. A returned refusal is recorded; a thrown failure records nothing.
 */
public interface IdempotentCommands {

    /** Must be called inside a transaction. */
    <T> T execute(Scope scope, String commandKey, String hash, Class<T> type, Supplier<T> effect);
}
