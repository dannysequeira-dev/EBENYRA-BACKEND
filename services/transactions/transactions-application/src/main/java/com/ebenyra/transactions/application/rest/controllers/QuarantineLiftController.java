package com.ebenyra.transactions.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import com.ebenyra.transactions.domain.service.dto.response.LiftReport;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineStatus;
import com.ebenyra.transactions.domain.service.policies.MoneyPermissions;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineLiftService;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The governed lift of a quarantine (ADR-021). It is not a normal-operation endpoint: it needs its own narrow
 * permission, which no shipped credential holds, and the database admits it only in the reconciliation phase of the
 * epoch that the verified lease names. It moves nothing and decides nothing.
 */
@RestController
public class QuarantineLiftController {

    private final QuarantineLiftService lifts;

    public QuarantineLiftController(QuarantineLiftService lifts) {
        this.lifts = lifts;
    }

    /**
     * @param tenantId the tenant of the scope of the quarantine, which the credential of the caller must cover
     * @param proof what the control plane returned when it authorized the lift
     */
    public record LiftBody(UUID tenantId, UUID bookId, LiftProof proof) {}

    @PostMapping("/v1/money/restore/incidents/{incidentId}/quarantines/{findingId}/lift")
    public LiftReport lift(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID incidentId,
            @PathVariable String findingId,
            @RequestBody LiftBody body) {
        caller.require(MoneyPermissions.RESTORE_LIFT);
        if (!findingId.matches("[A-Za-z0-9._+-]{1,64}")
                || body.tenantId() == null
                || body.bookId() == null
                || body.proof() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A lift names its finding, its scope and its proof");
        }
        return lifts.lift(incidentId, findingId, caller.scope(body.tenantId(), body.bookId()), body.proof());
    }

    /**
     * The reported status of a quarantine: ACTIVE, or LIFTED once a lift was recorded. The caller names the scope that it
     * asks about and its credential must cover it; the answer is the same as for an unknown finding when the quarantine
     * belongs to another scope or when its scope cannot be established.
     */
    @GetMapping("/v1/money/restore/quarantines/{findingId}")
    public Map<String, String> status(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String findingId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require(MoneyPermissions.RECOVERY_READ);
        if (!findingId.matches("[A-Za-z0-9._+-]{1,64}")) {
            throw Problem.invalid("INVALID_REQUEST", "A finding identifier is up to 64 letters, digits and . _ + -");
        }
        QuarantineStatus status =
                lifts.status(findingId, caller.scope(tenantId, bookId)).orElseThrow(Problem::notFound);
        return Map.of("findingId", findingId, "status", status.name());
    }
}
