package com.ebenyra.transactions.domain;

import java.util.UUID;

/** An unfinished operation. A blocked one does not advance until a person resolves it. */
public record PendingOperation(UUID operationId, boolean blocked) {}
