package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.ControlState;
import com.ebenyra.recoverycontrol.application.EvidenceService;
import com.ebenyra.recoverycontrol.application.IncidentBinding;
import com.ebenyra.recoverycontrol.application.IncidentService;
import com.ebenyra.recoverycontrol.application.IncidentView;
import com.ebenyra.recoverycontrol.application.LiftService;
import com.ebenyra.recoverycontrol.application.RecoveryPermissions;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** One operator may initiate an incident, because fencing is the safe direction. */
@RestController
@RequestMapping("/v1/recovery-control")
public class IncidentController {

    private final IncidentService incidents;
    private final EvidenceService evidence;
    private final LiftService lifts;

    public IncidentController(IncidentService incidents, EvidenceService evidence, LiftService lifts) {
        this.incidents = incidents;
        this.evidence = evidence;
        this.lifts = lifts;
    }

    public record Initiation(UUID incidentId, String reason) {}

    /**
     * @param scopes optional: the scopes ({@code tenant.book}) that the recovery runs must cover. Left out, nothing
     *     checks which scopes are run. An empty list, an entry that is not a scope and a repeated entry are refused.
     */
    public record Restore(Long checkpointSequence, Set<String> restoredServices, List<String> scopes) {

        public Restore {
            // A null entry becomes a name that no service has, and is refused as such.
            restoredServices = restoredServices == null
                    ? Set.of()
                    : Set.copyOf(
                            restoredServices.stream().map(Objects::toString).toList());
            // Kept as sent, so that a duplicate is refused by the use case and not corrected here. A null entry becomes
            // the
            // empty text, which is no scope and is refused as such.
            scopes = scopes == null
                    ? null
                    : List.copyOf(scopes.stream()
                            .map(scope -> scope == null ? "" : scope)
                            .toList());
        }
    }

    public record Step(String phase) {}

    /** @param statement Base64 of the canonical evidence statement */
    public record Evidence(String statement) {}

    @GetMapping("/state")
    public ControlState state(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        caller.require(RecoveryPermissions.READ);
        return incidents.state();
    }

    @PostMapping("/incidents")
    public IncidentView initiate(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Initiation request) {
        caller.require(RecoveryPermissions.INITIATE);
        if (request.incidentId() == null) {
            throw Problem.invalid("INVALID_REQUEST", "An incident is named by its caller, so that a retry is safe");
        }
        return incidents.initiate(request.incidentId(), request.reason(), caller.name());
    }

    /** What a restore tool checks before it replaces a database: the phase and the declared checkpoint. */
    @GetMapping("/incidents/{id}")
    public IncidentView incident(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        caller.require(RecoveryPermissions.READ);
        return incidents.incident(id);
    }

    @PostMapping("/incidents/{id}/restore-declaration")
    public IncidentView declareRestore(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody Restore request) {
        caller.require(RecoveryPermissions.OPERATE);
        if (request.checkpointSequence() == null) {
            throw Problem.invalid("INVALID_DECLARATION", "A restore names a checkpoint sequence, or 0 for nothing");
        }
        return incidents.declareRestore(
                id, request.checkpointSequence(), request.restoredServices(), request.scopes(), caller.name());
    }

    @PostMapping("/incidents/{id}/phase")
    public IncidentView advance(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody Step request) {
        caller.require(RecoveryPermissions.OPERATE);
        return incidents.advance(id, request.phase(), caller.name());
    }

    /** Which caller may state which evidence is decided by the use case. */
    @PostMapping("/incidents/{id}/evidence")
    public EvidenceService.Receipt submit(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody Evidence request) {
        byte[] statement = Requests.bytes(request.statement(), Requests.MAX_EVIDENCE_TEXT);
        // That Transactions applied a lift is not evidence of a run: it is kept with the lift that it applied.
        if (LiftStatements.Applied.isApplied(statement)) {
            return lifts.recordApplied(id, statement, caller);
        }
        return evidence.submit(id, statement, caller);
    }

    /** @param tenantId the tenant of the scope that the run will check; the book is its other half */
    public record RunRequest(UUID tenantId, UUID bookId) {}

    /**
     * A ticket for a run of one scope. Reconciliation asks for it before it reads anything; the sequence it gets is
     * the one its statement must state.
     */
    @PostMapping("/incidents/{id}/runs")
    public EvidenceService.RunTicket ticket(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody RunRequest request) {
        return evidence.issueRunTicket(id, request.tenantId(), request.bookId(), caller);
    }

    @GetMapping("/incidents/{id}/binding")
    public IncidentBinding binding(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        caller.require(RecoveryPermissions.READ);
        return incidents.binding(id);
    }
}
