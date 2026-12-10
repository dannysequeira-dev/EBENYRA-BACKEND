package com.ebenyra.transactions.adapter.in.web;

import com.ebenyra.platform.Caller;
import com.ebenyra.platform.core.LiftVerifier;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.transactions.application.MoneyPermissions;
import com.ebenyra.transactions.application.QuarantineLiftService;
import com.ebenyra.transactions.domain.QuarantineLift;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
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
    public record LiftBody(UUID tenantId, UUID bookId, LiftVerifier.Proof proof) {}

    @PostMapping("/v1/money/restore/incidents/{incidentId}/quarantines/{findingId}/lift")
    public QuarantineLiftService.Report lift(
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

    /** The reported status of a quarantine: ACTIVE, or LIFTED once a lift was recorded. */
    @GetMapping("/v1/money/restore/quarantines/{findingId}")
    public Map<String, String> status(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable String findingId) {
        caller.require(MoneyPermissions.RECOVERY_READ);
        QuarantineLift.Status status = lifts.status(findingId).orElseThrow(Problem::notFound);
        return Map.of("findingId", findingId, "status", status.name());
    }
}
