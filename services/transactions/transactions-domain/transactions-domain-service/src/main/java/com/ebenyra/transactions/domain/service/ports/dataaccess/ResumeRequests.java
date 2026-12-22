package com.ebenyra.transactions.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.ResumeRequest;
import com.ebenyra.transactions.domain.core.valueobjects.Blockage;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedOperation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The resolution workflow of blocked operations. */
public interface ResumeRequests {

    List<UnfinishedOperation> unfinished(Scope scope, int limit);

    /** Locks the operation, so that a request and its approval see one blockage. */
    Optional<Blockage> lock(Scope scope, UUID operationId);

    boolean insertRequest(UUID id, UUID operationId, long epoch, String requestedBy, String reason);

    Optional<ResumeRequest> pendingRequest(UUID requestId, UUID operationId, long epoch);

    void approve(UUID requestId, String approvedBy);

    /** Must commit with the approval. The new epoch fences out earlier workers. */
    void unblock(UUID operationId);
}
