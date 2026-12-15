package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.ResumeRequest;
import com.ebenyra.transactions.domain.core.events.OperationEvent;
import com.ebenyra.transactions.domain.service.dto.response.UnfinishedOperationView;
import com.ebenyra.transactions.domain.service.mappers.MoneyViews;
import com.ebenyra.transactions.domain.service.mappers.OperationMessages;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import com.ebenyra.transactions.domain.service.ports.dataaccess.ResumeRequests;
import com.ebenyra.transactions.domain.service.ports.input.service.RecoveryService;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import java.util.List;
import java.util.UUID;

/**
 * Visibility of unfinished operations, and the one governed resolution of a blocked one: resume,
 * requested by one credential and approved by another. Resuming only re-sends the same idempotent
 * command. No credential holds these permissions in the shipped configuration, because staff
 * identity (S02) and audit (S32) do not exist yet.
 */
public class RecoveryServiceImpl implements RecoveryService {

    private final ResumeRequests requests;
    private final OperationEvents events;
    private final UnitOfWork transaction;

    public RecoveryServiceImpl(ResumeRequests requests, OperationEvents events, UnitOfWork transaction) {
        this.requests = requests;
        this.events = events;
        this.transaction = transaction;
    }

    @Override
    public List<UnfinishedOperationView> unfinished(Actor caller, Scope scope, int limit) {
        return transaction.readOnly(() -> {
            caller.require(MoneyPermissions.RECOVERY_READ);
            if (limit < 1 || limit > 500) {
                throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
            }
            return requests.unfinished(scope, limit).stream()
                    .map(MoneyViews::of)
                    .toList();
        });
    }

    @Override
    public UUID requestResume(Actor caller, Scope scope, UUID operationId, String reason) {
        return transaction.admittedCall(AdmissionMode.REGULAR, () -> {
            caller.require(MoneyPermissions.RECOVERY_REQUEST);
            if (reason == null || reason.isBlank() || reason.length() > 500) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of up to 500 characters is required");
            }
            long epoch = blockedEpoch(scope, operationId);
            UUID id = UUID.randomUUID();
            if (!requests.insertRequest(id, operationId, epoch, caller.name(), reason)) {
                throw Problem.conflict("RESUME_ALREADY_REQUESTED", "This blockage already has a request");
            }
            return id;
        });
    }

    @Override
    public void approveResume(Actor caller, Scope scope, UUID operationId, UUID requestId) {
        transaction.admittedRun(AdmissionMode.REGULAR, () -> {
            caller.require(MoneyPermissions.RECOVERY_APPROVE);
            long epoch = blockedEpoch(scope, operationId);
            ResumeRequest request = requests.pendingRequest(requestId, operationId, epoch)
                    .orElseThrow(() ->
                            Problem.conflict("RESUME_REQUEST_NOT_PENDING", "No pending request matches this blockage"));
            request.requireApprover(caller.name());
            requests.approve(requestId, caller.name());
            requests.unblock(operationId);
            events.publish(
                    scope, OperationMessages.of(operationId, new OperationEvent.RecoveryResumed(requestId, epoch)));
        });
    }

    private long blockedEpoch(Scope scope, UUID operationId) {
        return requests.lock(scope, operationId).orElseThrow(Problem::notFound).requireBlocked();
    }
}
