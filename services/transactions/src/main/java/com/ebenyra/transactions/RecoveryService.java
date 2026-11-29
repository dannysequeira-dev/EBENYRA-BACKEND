package com.ebenyra.transactions;

import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Caller;
import com.ebenyra.platform.CallerPolicy;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.ServiceAuthProperties;
import com.ebenyra.platform.core.Scope;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Visibility of unfinished operations, and the one governed resolution of a blocked one: resume,
 * requested by one credential and approved by another. Resuming only re-sends the same idempotent
 * command. No credential holds these permissions in the shipped configuration, because staff
 * identity (S02) and audit (S32) do not exist yet.
 */
@Service
public class RecoveryService {

    static final String READ = "money:recovery:read";
    static final String REQUEST = "money:recovery:request";
    static final String APPROVE = "money:recovery:approve";

    private final RecoveryStore store;
    private final Outbox outbox;

    public RecoveryService(RecoveryStore store, Outbox outbox, ServiceAuthProperties auth) {
        CallerPolicy.requireExplicitScopes(auth, Set.of(READ, REQUEST, APPROVE));
        CallerPolicy.requireSeparation(auth, REQUEST, APPROVE);
        this.store = store;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true)
    public List<UnfinishedOperation> unfinished(Caller caller, Scope scope, int limit) {
        caller.require(READ);
        if (limit < 1 || limit > 500) {
            throw ApiException.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return store.unfinished(scope, limit);
    }

    @Transactional
    public UUID requestResume(Caller caller, Scope scope, UUID operationId, String reason) {
        caller.require(REQUEST);
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw ApiException.invalid("REASON_REQUIRED", "A reason of up to 500 characters is required");
        }
        long epoch = blockedEpoch(scope, operationId);
        UUID id = UUID.randomUUID();
        if (!store.insertRequest(id, operationId, epoch, caller.name(), reason)) {
            throw ApiException.conflict("RESUME_ALREADY_REQUESTED", "This blockage already has a request");
        }
        return id;
    }

    @Transactional
    public void approveResume(Caller caller, Scope scope, UUID operationId, UUID requestId) {
        caller.require(APPROVE);
        long epoch = blockedEpoch(scope, operationId);
        String requester = store.pendingRequester(requestId, operationId, epoch)
                .orElseThrow(() -> ApiException.conflict(
                        "RESUME_REQUEST_NOT_PENDING", "No pending request matches this blockage"));
        if (requester.equals(caller.name())) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "SAME_PRINCIPAL", "The requester cannot approve the request", false);
        }
        store.approve(requestId, caller.name());
        store.unblock(operationId);
        outbox.append(
                scope,
                "MoneyOperationRecoveryResumed",
                "MoneyOperation",
                operationId,
                epoch + 1,
                Map.of("requestId", requestId.toString()));
    }

    private long blockedEpoch(Scope scope, UUID operationId) {
        RecoveryStore.Blockage blockage = store.lock(scope, operationId).orElseThrow(ApiException::notFound);
        if (!blockage.blocked()) {
            throw ApiException.conflict("NOT_BLOCKED", "The operation is not blocked");
        }
        return blockage.leaseEpoch();
    }
}
