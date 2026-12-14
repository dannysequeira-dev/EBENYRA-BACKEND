package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.response.UnfinishedOperationView;
import java.util.List;
import java.util.UUID;

/** Visibility of unfinished operations, and the one governed resolution of a blocked one. */
public interface RecoveryService {

    List<UnfinishedOperationView> unfinished(Actor caller, Scope scope, int limit);

    UUID requestResume(Actor caller, Scope scope, UUID operationId, String reason);

    /** The approval, the unblock and the fact commit together; the database requires it. */
    void approveResume(Actor caller, Scope scope, UUID operationId, UUID requestId);
}
