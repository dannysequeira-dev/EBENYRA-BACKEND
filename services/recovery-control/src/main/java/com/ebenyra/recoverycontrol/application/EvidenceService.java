package com.ebenyra.recoverycontrol.application;

import com.ebenyra.platform.core.Actor;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.RunTickets;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceLimitExceeded;
import com.ebenyra.recoverycontrol.domain.EvidenceLimits;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Keeps the evidence of the current incident. Each service states only its own kind of evidence, and
 * only an operator reviews an escalation.
 */
public class EvidenceService {

    private final RecoveryContext context;
    private final ControlHeads heads;
    private final ControlLog log;
    private final Incidents incidents;
    private final IncidentEvidence evidence;
    private final RunTickets tickets;
    private final ApprovalVoiding voiding;
    private final EvidenceLimits limits;
    private final UnitOfWork transaction;

    public EvidenceService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            RunTickets tickets,
            ApprovalVoiding voiding,
            EvidenceLimits limits,
            UnitOfWork transaction) {
        this.context = context;
        this.heads = heads;
        this.log = log;
        this.incidents = incidents;
        this.evidence = evidence;
        this.tickets = tickets;
        this.voiding = voiding;
        this.limits = limits;
        this.transaction = transaction;
    }

    /** What was kept, and how the incident stands after it. */
    public record Receipt(String kind, String key, String digest, String phase) {}

    /**
     * Stating the same evidence again changes nothing. New evidence for frozen evidence unfreezes it,
     * so that no approval covers less than there is.
     *
     * <p>Only the statement that is submitted is parsed. What is already kept is read from its summary, and only the
     * part that this one submission is compared with. A submission that would exceed a limit on the evidence of the
     * incident is refused with {@code EVIDENCE_LIMIT} (409), entered in the control log, and makes the incident
     * ineligible for good.
     */
    public Receipt submit(UUID incidentId, byte[] statement, Actor actor) {
        SubmittedEvidence submitted = SubmittedEvidence.parse(statement);
        requireSubmitter(submitted.item(), actor);
        try {
            return transaction.call(() -> keep(incidentId, submitted, statement, actor));
        } catch (EvidenceLimitExceeded exceeded) {
            recordBreach(incidentId, submitted, exceeded, actor);
            throw exceeded;
        }
    }

    private Receipt keep(UUID incidentId, SubmittedEvidence submitted, byte[] statement, Actor actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        Optional<String> earlier = evidence.keptDigest(incidentId, submitted.item());
        if (earlier.isPresent()) {
            if (!earlier.get().equals(submitted.digest())) {
                throw Problem.conflict("EVIDENCE_CONFLICT", "Other evidence is kept under the same key");
            }
            return receipt(submitted, incident.phase());
        }
        incident.requireAccepts(submitted);
        EvidenceSet relevant = evidence.relevantTo(incidentId, submitted.item());
        relevant.requireReviewable(submitted.item());
        relevant.requireQuarantinable(submitted.item());
        if (submitted.item() instanceof EvidenceItem.Run run) {
            requireCurrentTicket(incidentId, run);
            requireFreshFindings(incidentId, run);
        }
        requireWithinLimits(incidentId, submitted);
        long sequence = log.enter("EVIDENCE_KEPT", statement, actor.name());
        evidence.keep(submitted, sequence, limits);
        if (incident.phase() != RecoveryPhase.AWAITING_AUTHORIZATION) {
            return receipt(submitted, incident.phase());
        }
        return receipt(submitted, unfreeze(incident, sequence, actor.name()).phase());
    }

    /**
     * The limits are checked here, under the lock of the head that serializes every submission, and again by a trigger
     * of the database. A run counts against the runs of its scope; every statement counts against the bytes of the
     * incident; a run counts against its findings.
     */
    private void requireWithinLimits(UUID incidentId, SubmittedEvidence submitted) {
        EvidenceItem.Run run = submitted.item() instanceof EvidenceItem.Run kept ? kept : null;
        IncidentEvidence.Usage usage = evidence.usage(incidentId, run == null ? null : run.scope());
        if (run != null && usage.runsInScope() >= limits.maxRunsPerScope()) {
            throw new EvidenceLimitExceeded(
                    EvidenceLimitExceeded.Limit.RUNS_PER_SCOPE,
                    "The scope " + run.scope() + " already has " + usage.runsInScope() + " runs, the most that an"
                            + " incident keeps for one scope");
        }
        long bytes = submitted.statement().bytes().length;
        if (usage.bytes() + bytes > limits.maxBytesPerIncident()) {
            throw new EvidenceLimitExceeded(
                    EvidenceLimitExceeded.Limit.BYTES_PER_INCIDENT,
                    "The incident holds " + usage.bytes() + " bytes of evidence and keeps at most "
                            + limits.maxBytesPerIncident());
        }
        if (run != null && usage.findings() + run.findingCount() > limits.maxFindingsPerIncident()) {
            throw new EvidenceLimitExceeded(
                    EvidenceLimitExceeded.Limit.FINDINGS_PER_INCIDENT,
                    "The incident states " + usage.findings() + " findings and keeps at most "
                            + limits.maxFindingsPerIncident());
        }
    }

    /** In a transaction of its own, because the one that was refused is rolled back. */
    private void recordBreach(
            UUID incidentId, SubmittedEvidence submitted, EvidenceLimitExceeded exceeded, Actor actor) {
        String scope = submitted.item() instanceof EvidenceItem.Run run ? run.scope() : null;
        transaction.run(() -> {
            long sequence = log.enter(
                    "EVIDENCE_LIMIT",
                    LogEntries.of(
                            "evidence-limit",
                            LogEntries.field("incident", incidentId),
                            LogEntries.field("limit", exceeded.limit().name()),
                            LogEntries.field("scope", scope == null ? "-" : scope),
                            LogEntries.field("submission", submitted.digest())),
                    actor.name());
            evidence.recordLimitBreach(incidentId, sequence, exceeded.limit().name(), scope, submitted.digest());
        });
    }

    /** What a ticket says: the sequence that orders the runs of one scope of one incident. */
    public record RunTicket(UUID incidentId, String scope, long runSequence) {}

    /**
     * Orders the runs of one scope. The ticket is issued before the run reads anything, so that a run that began
     * later holds a higher ticket, whatever order the statements arrive in. Each request takes a new sequence.
     *
     * <p>A ticket issued while the evidence is frozen unfreezes it and voids the pending approvals, as new evidence
     * does, and the incident is not eligible again until the run that holds the ticket is kept.
     */
    public RunTicket issueRunTicket(UUID incidentId, UUID tenantId, UUID bookId, Actor actor) {
        if (!actor.has(RecoveryPermissions.EVIDENCE) || !"reconciliation".equals(actor.name())) {
            throw Problem.forbidden();
        }
        if (tenantId == null || bookId == null) {
            throw Problem.invalid("INVALID_REQUEST", "A run ticket names a tenant and a book");
        }
        String scope = tenantId + "." + bookId;
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, incidentId);
            incident.requireAcceptsRunTicket();
            incident.requireScopeDeclared(scope);
            long sequence = tickets.next(incidentId, scope);
            long logged = log.enter(
                    "RUN_TICKET",
                    LogEntries.of(
                            "run-ticket",
                            LogEntries.field("incident", incidentId.toString()),
                            LogEntries.field(
                                    "epoch", Long.toString(incident.epoch().value())),
                            LogEntries.field("scope", scope),
                            LogEntries.field("run-sequence", Long.toString(sequence))),
                    actor.name());
            tickets.issue(incidentId, scope, sequence, logged);
            // A ticket is a run that has begun and is not kept: until it is, the incident is not eligible, so what the
            // authorities were shown no longer covers what there is. Like new evidence it unfreezes and voids.
            if (incident.phase() == RecoveryPhase.AWAITING_AUTHORIZATION) {
                unfreeze(incident, logged, actor.name());
            }
            return new RunTicket(incidentId, scope, sequence);
        });
    }

    /** Only the run that holds the highest ticket of its scope is kept: a run that began earlier is superseded. */
    private void requireCurrentTicket(UUID incidentId, EvidenceItem.Run run) {
        OptionalLong highest = tickets.highest(incidentId, run.scope());
        if (highest.isEmpty() || highest.getAsLong() != run.runSequence()) {
            throw Problem.conflict(
                    "RUN_SUPERSEDED",
                    "The run holds ticket " + run.runSequence() + " and the highest ticket of its scope is "
                            + (highest.isEmpty() ? "none" : Long.toString(highest.getAsLong())));
        }
    }

    /** A finding identifier names one finding of one scope in the whole incident. */
    private void requireFreshFindings(UUID incidentId, EvidenceItem.Run run) {
        Map<String, String> seen = evidence.findingScopes(
                incidentId,
                run.findings().stream().map(EvidenceItem.Run.Finding::id).toList());
        seen.forEach((id, scope) -> {
            if (!scope.equals(run.scope())) {
                throw Problem.conflict(
                        "FINDING_ID_REUSED", "Finding " + id + " was already stated in the scope " + scope);
            }
        });
    }

    private RecoveryIncident unfreeze(RecoveryIncident incident, long sequence, String actor) {
        voiding.voidPending(
                approval -> approval.approval().statement().incident().equals(incident.id()),
                "EVIDENCE_CHANGED",
                actor);
        RecoveryIncident reconciling = incident.unfreeze();
        // Written first: the database clears frozen evidence only while the head still awaits.
        incidents.keepFreeze(reconciling);
        heads.move(reconciling.phase(), sequence);
        return reconciling;
    }

    private static void requireSubmitter(EvidenceItem item, Actor actor) {
        boolean permitted = switch (item.submitter()) {
            case OPERATOR -> actor.has(RecoveryPermissions.OPERATE);
            case RECONCILIATION -> actor.has(RecoveryPermissions.EVIDENCE) && "reconciliation".equals(actor.name());
            case TRANSACTIONS -> actor.has(RecoveryPermissions.EVIDENCE) && "transactions".equals(actor.name());
        };
        if (!permitted) {
            throw Problem.forbidden();
        }
    }

    private static Receipt receipt(SubmittedEvidence submitted, RecoveryPhase phase) {
        return new Receipt(submitted.item().kind().name(), submitted.item().key(), submitted.digest(), phase.name());
    }
}
