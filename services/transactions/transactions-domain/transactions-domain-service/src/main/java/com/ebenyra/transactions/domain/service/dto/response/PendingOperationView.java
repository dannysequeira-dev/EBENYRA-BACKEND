package com.ebenyra.transactions.domain.service.dto.response;

import java.util.UUID;

/** An unfinished operation. A blocked one does not advance until a person resolves it. */
public record PendingOperationView(UUID operationId, boolean blocked) {}
