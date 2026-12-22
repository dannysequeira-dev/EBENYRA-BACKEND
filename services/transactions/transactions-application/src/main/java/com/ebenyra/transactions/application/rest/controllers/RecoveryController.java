package com.ebenyra.transactions.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.transactions.domain.service.dto.response.UnfinishedOperationView;
import com.ebenyra.transactions.domain.service.ports.input.service.RecoveryService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operational recovery API. */
@RestController
@RequestMapping("/v1/money/recovery/operations")
public class RecoveryController {

    private final RecoveryService recovery;

    public RecoveryController(RecoveryService recovery) {
        this.recovery = recovery;
    }

    public record UnfinishedOperations(List<UnfinishedOperationView> operations) {
        public UnfinishedOperations {
            operations = List.copyOf(operations);
        }
    }

    public record ResumeRequest(UUID tenantId, UUID bookId, String reason) {}

    public record ResumeRequestCreated(UUID requestId) {}

    public record ResumeApproval(UUID tenantId, UUID bookId, UUID requestId) {}

    @GetMapping
    public UnfinishedOperations unfinished(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "100") int limit) {
        return new UnfinishedOperations(recovery.unfinished(caller, caller.scope(tenantId, bookId), limit));
    }

    @PostMapping("/{operationId}/resume-requests")
    public ResumeRequestCreated request(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID operationId,
            @RequestBody ResumeRequest request) {
        return new ResumeRequestCreated(recovery.requestResume(
                caller, caller.scope(request.tenantId(), request.bookId()), operationId, request.reason()));
    }

    @PostMapping("/{operationId}/resume-approvals")
    public void approve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID operationId,
            @RequestBody ResumeApproval request) {
        if (request.requestId() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        recovery.approveResume(
                caller, caller.scope(request.tenantId(), request.bookId()), operationId, request.requestId());
    }
}
