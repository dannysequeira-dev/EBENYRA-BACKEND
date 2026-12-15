package com.ebenyra.transactions.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineReport;
import com.ebenyra.transactions.domain.service.dto.response.ReassertionReport;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineService;
import com.ebenyra.transactions.domain.service.ports.input.service.ReassertionService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The commands of a recovery after a restore: send the recorded steps again, and isolate what is lost or
 * ambiguous. Neither creates, releases, reverses or compensates anything. No shipped credential holds
 * their permissions.
 */
@RestController
public class RestoreRecoveryController {

    private final ReassertionService reassertion;
    private final QuarantineService quarantine;

    public RestoreRecoveryController(ReassertionService reassertion, QuarantineService quarantine) {
        this.reassertion = reassertion;
        this.quarantine = quarantine;
    }

    /** Without a scope, every scope of the deployment is reasserted. */
    public record ReassertionRequest(UUID incidentId, UUID tenantId, UUID bookId) {}

    /** The findings are those of one scope, which the credential of the caller must cover. */
    public record QuarantineRequest(UUID incidentId, UUID tenantId, UUID bookId, List<Item> findings) {

        public QuarantineRequest {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }

        public record Item(
                String findingId,
                QuarantineFinding.Category category,
                UUID subject,
                UUID expectedOperation,
                String intentHash) {}
    }

    @PostMapping("/v1/money/restore/reassertions")
    public ReassertionReport reassert(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody ReassertionRequest request) {
        caller.require(MoneyPermissions.RESTORE_REASSERT);
        if ((request.tenantId() == null) != (request.bookId() == null)) {
            throw Problem.invalid("INVALID_REQUEST", "A scope names its tenant and its book");
        }
        // Without a scope every tenant and book is reasserted, which needs its own permission: the permission
        // to reassert one scope is judged against the scopes of the credential.
        if (request.tenantId() == null) {
            caller.require(MoneyPermissions.RESTORE_REASSERT_ALL);
        }
        Scope scope = request.tenantId() == null ? null : caller.scope(request.tenantId(), request.bookId());
        return reassertion.reassert(incident(request.incidentId()), scope);
    }

    @PostMapping("/v1/money/restore/quarantine")
    public QuarantineReport quarantine(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody QuarantineRequest request) {
        caller.require(MoneyPermissions.RESTORE_QUARANTINE);
        List<QuarantineFinding> entries = request.findings().stream()
                .map(item -> {
                    if (item.findingId() == null
                            || item.category() == null
                            || item.subject() == null
                            || item.expectedOperation() == null
                            || item.intentHash() == null
                            || !item.intentHash().matches("[0-9a-f]{64}")
                            || !item.findingId().matches("[A-Za-z0-9._+-]{1,64}")) {
                        throw Problem.invalid("INVALID_REQUEST", "A quarantined finding is fully and well stated");
                    }
                    return new QuarantineFinding(
                            item.findingId(),
                            item.category(),
                            item.subject(),
                            item.expectedOperation(),
                            item.intentHash());
                })
                .toList();
        if (request.tenantId() == null || request.bookId() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A quarantine names the tenant and the book of its findings");
        }
        return quarantine.quarantine(
                incident(request.incidentId()), caller.scope(request.tenantId(), request.bookId()), entries);
    }

    private static UUID incident(UUID incidentId) {
        if (incidentId == null) {
            throw Problem.invalid("INVALID_REQUEST", "A recovery names its incident");
        }
        return incidentId;
    }
}
