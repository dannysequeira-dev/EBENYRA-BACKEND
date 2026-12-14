package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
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
import com.ebenyra.recoverycontrol.domain.RunTicketLimitExceeded;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import com.ebenyra.recoverycontrol.domain.TicketLimits;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the evidence of the current incident. Each service states only its own kind of evidence, and
 * only an operator reviews an escalation.
 */
public class EvidenceService {

    private static final Logger LOG = LoggerFactory.getLogger(EvidenceService.class);

    /** The reasons that a ticket states: why it was issued, and what it supersedes. */
    public static final String TICKET_NEW_RUN = "NEW_RUN";

    public static final String TICKET_SUPERSEDES_OUTSTANDING = "SUPERSEDES_OUTSTANDING";
    public static final String TICKET_SUPERSEDES_AWAITING = "SUPERSEDES_AWAITING";

    /** Why approvals are voided by a ticket: distinct from new evidence, so that the audit says which it was. */
    public static final String TICKET_VOIDS_APPROVALS = "RUN_TICKET_ISSUED";

    private final RecoveryContext context;
    private final ControlHeads heads;
    private final ControlLog log;
    private final Incidents incidents;
    private final IncidentEvidence evidence;
    private final RunTickets tickets;
    private final ApprovalVoiding voiding;
    private final EvidenceLimits limits;
    private final TicketLimits ticketLimits;
    private final ControlClock clock;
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
            TicketLimits ticketLimits,
            ControlClock clock,
            UnitOfWork transaction) {
        this.context = context;
        this.heads = heads;
        this.log = log;
        this.incidents = incidents;
        this.evidence = evidence;
        this.tickets = tickets;
        this.voiding = voiding;
        this.limits = limits;
        this.ticketLimits = ticketLimits;
        this.clock = clock;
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
        evidence.keep(submitted, sequence);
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
     * <p>Only Reconciliation's credential may ask, only while the incident reconciles or awaits authorization, and
     * every request is serialized under the lock of the head. A ticket supersedes the outstanding one before it: a
     * ticket that has no kept run never counts as resolved, and the incident is not eligible until a run is kept under
     * the newest ticket. The log entry says why the ticket was issued (the reason) and which ticket it superseded.
     *
     * <p>A ticket issued while the evidence is frozen unfreezes it and voids the pending approvals, each with a log
     * entry, as new evidence does: an approval that was given for the evidence as it stood can never reopen the
     * environment again.
     *
     * <p>The tickets of a scope are bounded ({@link TicketLimits}), so that neither a run that crashes again and again
     * nor a stream of requests grows them without end: a request beyond a bound is refused with
     * {@code RUN_TICKET_LIMIT} (409), and entered in the control log at most once in a quarter of an hour for a scope.
     * A refusal changes nothing else: it neither makes the incident eligible nor unfreezes it.
     */
    public RunTicket issueRunTicket(UUID incidentId, UUID tenantId, UUID bookId, Actor actor) {
        if (!actor.has(RecoveryPermissions.EVIDENCE) || !"reconciliation".equals(actor.name())) {
            throw Problem.forbidden();
        }
        if (tenantId == null || bookId == null) {
            throw Problem.invalid("INVALID_REQUEST", "A run ticket names a tenant and a book");
        }
        String scope = tenantId + "." + bookId;
        try {
            return transaction.call(() -> issue(incidentId, scope, actor));
        } catch (RunTicketLimitExceeded refused) {
            recordTicketRefusal(incidentId, scope, refused, actor);
            throw refused;
        }
    }

    private RunTicket issue(UUID incidentId, String scope, Actor actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        incident.requireAcceptsRunTicket();
        incident.requireScopeDeclared(scope);
        RunTickets.Standing standing = tickets.standing(incidentId, scope);
        if (standing.highest() >= ticketLimits.maxPerScope()) {
            throw new RunTicketLimitExceeded(
                    RunTicketLimitExceeded.Limit.TICKETS_PER_SCOPE,
                    standing.highest(),
                    "The scope has taken " + standing.highest() + " tickets, the most that an incident allows");
        }
        if (standing.outstanding() >= ticketLimits.maxOutstandingPerScope()) {
            throw new RunTicketLimitExceeded(
                    RunTicketLimitExceeded.Limit.OUTSTANDING_TICKETS,
                    standing.highest(),
                    "The scope has " + standing.outstanding() + " outstanding tickets, the most that an incident"
                            + " allows: keep a run under the newest ticket, " + standing.highest());
        }
        long sequence = standing.highest() + 1;
        boolean awaiting = incident.phase() == RecoveryPhase.AWAITING_AUTHORIZATION;
        boolean supersedes = standing.outstanding() > 0;
        String reason =
                awaiting ? TICKET_SUPERSEDES_AWAITING : supersedes ? TICKET_SUPERSEDES_OUTSTANDING : TICKET_NEW_RUN;
        long logged = log.enter(
                "RUN_TICKET",
                LogEntries.of(
                        "run-ticket",
                        LogEntries.field("incident", incidentId.toString()),
                        LogEntries.field("epoch", Long.toString(incident.epoch().value())),
                        LogEntries.field("scope", scope),
                        LogEntries.field("run-sequence", Long.toString(sequence)),
                        LogEntries.field("reason", reason),
                        LogEntries.field("supersedes", supersedes ? Long.toString(standing.highest()) : "-")),
                actor.name());
        tickets.issue(incidentId, scope, sequence, logged);
        // A ticket is a run that has begun and is not kept: until it is, the incident is not eligible, so what the
        // authorities were shown no longer covers what there is. Like new evidence it unfreezes and voids.
        if (awaiting) {
            unfreeze(incident, logged, actor.name(), TICKET_VOIDS_APPROVALS);
        }
        return new RunTicket(incidentId, scope, sequence);
    }

    /**
     * In a transaction of its own, because the one that was refused is rolled back. Never fails the refusal: the
     * incident is ineligible because of its tickets, not because of this entry.
     */
    private void recordTicketRefusal(UUID incidentId, String scope, RunTicketLimitExceeded refused, Actor actor) {
        try {
            transaction.run(() -> {
                context.lockedHead();
                Instant now = clock.now();
                if (!TicketLimits.refusalLogDue(
                        tickets.lastRefusalLogged(incidentId, scope).orElse(null), now)) {
                    return;
                }
                long highest = tickets.highest(incidentId, scope).orElse(0);
                long sequence = log.enter(
                        "RUN_TICKET_REFUSED",
                        LogEntries.of(
                                "run-ticket-refused",
                                LogEntries.field("incident", incidentId.toString()),
                                LogEntries.field("scope", scope),
                                LogEntries.field("limit", refused.limit().name()),
                                LogEntries.field("highest-ticket", Long.toString(highest))),
                        actor.name());
                tickets.recordRefusal(
                        incidentId, scope, sequence, refused.limit().name(), highest, now);
            });
        } catch (RuntimeException unrecorded) {
            LOG.error("A refused run ticket for {} could not be entered in the control log", scope, unrecorded);
        }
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
        return unfreeze(incident, sequence, actor, "EVIDENCE_CHANGED");
    }

    private RecoveryIncident unfreeze(RecoveryIncident incident, long sequence, String actor, String voidReason) {
        voiding.voidPending(
                approval -> approval.approval().statement().incident().equals(incident.id()), voidReason, actor);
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
