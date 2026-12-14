package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.application.port.BackupCheckpoints;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.CheckpointSequence;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.EvidenceEntry;
import com.ebenyra.recoverycontrol.domain.EvidenceFreeze;
import com.ebenyra.recoverycontrol.domain.EvidenceLimits;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.FenceTiming;
import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.Participant;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.RestoreDeclaration;
import com.ebenyra.recoverycontrol.domain.SubmittedEvidence;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Initiates incidents and moves the current one along its recovery. Nothing here reaches {@code
 * OPEN}: only an authorized reopening does.
 */
public class IncidentService {

    private static final Logger LOG = LoggerFactory.getLogger(IncidentService.class);

    private final RecoveryContext context;
    private final ControlHeads heads;
    private final ControlLog log;
    private final Incidents incidents;
    private final IncidentEvidence evidence;
    private final BackupCheckpoints checkpoints;
    private final GateAcknowledgements acknowledgements;
    private final Watermarks watermarks;
    private final ControlClock clock;
    private final ApprovalVoiding voiding;
    private final FenceTiming timing;
    private final EvidenceLimits limits;
    private final UnitOfWork transaction;

    public IncidentService(
            RecoveryContext context,
            ControlHeads heads,
            ControlLog log,
            Incidents incidents,
            IncidentEvidence evidence,
            BackupCheckpoints checkpoints,
            GateAcknowledgements acknowledgements,
            Watermarks watermarks,
            ControlClock clock,
            ApprovalVoiding voiding,
            FenceTiming timing,
            EvidenceLimits limits,
            UnitOfWork transaction) {
        this.context = context;
        this.heads = heads;
        this.log = log;
        this.incidents = incidents;
        this.evidence = evidence;
        this.checkpoints = checkpoints;
        this.acknowledgements = acknowledgements;
        this.watermarks = watermarks;
        this.clock = clock;
        this.voiding = voiding;
        this.timing = timing;
        this.limits = limits;
        this.transaction = transaction;
    }

    /**
     * Formally initiates an incident, which advances the recovery epoch by one. Repeating the same
     * request changes nothing, so a retry never advances it twice.
     */
    public IncidentView initiate(UUID id, String reason, String actor) {
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            Optional<RecoveryIncident> known = incidents.find(id, head.phase());
            if (known.isPresent()) {
                RecoveryIncident earlier = known.get();
                if (!earlier.reason().equals(reason) || !earlier.initiatedBy().equals(actor)) {
                    throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The incident was initiated with another request");
                }
                boolean current = head.incident().map(id::equals).orElse(false);
                return IncidentView.of(earlier, current ? head.phase().name() : IncidentView.SUPERSEDED);
            }
            // The clock is read under the lock: no lease that saw the earlier head was issued later.
            RecoveryIncident incident = RecoveryIncident.initiate(head, id, reason, actor, clock.now());
            long sequence = log.enter(
                    "INCIDENT_INITIATED",
                    LogEntries.of(
                            "incident",
                            LogEntries.field("incident", id),
                            LogEntries.field("epoch", incident.epoch().value()),
                            LogEntries.field("reason-digest", Digests.sha256Hex(reason))),
                    actor);
            heads.fence(incident.epoch(), id, sequence);
            incidents.open(incident);
            voiding.voidPending(approval -> true, "SUPERSEDED_BY_INCIDENT", actor);
            LOG.warn(
                    "Recovery incident {} started epoch {}",
                    id,
                    incident.epoch().value());
            return IncidentView.of(incident);
        });
    }

    /**
     * Declares the current incident fenced once its quiet period has passed and the services that
     * still answer have fenced their gates. Does nothing otherwise.
     *
     * @return whether the phase changed
     */
    public boolean completeFencing() {
        return transaction.call(() -> {
            Optional<ControlHead> fencing = heads.lock().filter(head -> head.phase() == RecoveryPhase.FENCING);
            if (fencing.isEmpty() || fencing.get().incident().isEmpty()) {
                return false;
            }
            ControlHead head = context.lockedHead();
            UUID id = head.incident().orElseThrow(Problem::notFound);
            RecoveryIncident incident = context.read(id, head.phase());
            Optional<RecoveryIncident> fenced = incident.fenced(
                    clock.now(),
                    timing,
                    watermarks.seenSince(incident.initiatedAt()),
                    acknowledgements.reported(id, GateReport.GatePhase.FENCED));
            fenced.ifPresent(next -> enter(next, "control-plane"));
            return fenced.isPresent();
        });
    }

    /** Records what is about to be restored, before it is. Repeating it changes nothing. */
    public IncidentView declareRestore(UUID id, long checkpointSequence, Set<String> restoredServices, String actor) {
        return declareRestore(id, checkpointSequence, restoredServices, null, actor);
    }

    /**
     * @param scopes the scopes that the recovery runs must cover, {@code tenant.book} each; {@code null} when the
     *     operator declares none. The control plane cannot know which scopes exist: this is the operator's list, and
     *     it is signed into the evidence digest. It does not close N3.
     */
    public IncidentView declareRestore(
            UUID id, long checkpointSequence, Set<String> restoredServices, List<String> scopes, String actor) {
        if (checkpointSequence < 0 || restoredServices == null) {
            throw Problem.invalid("INVALID_DECLARATION", "A restore names a sequence and a set of services");
        }
        List<String> declaredScopes = RestoreDeclaration.scopesOf(scopes);
        Set<Participant> restored = restoredServices.stream()
                .map(name -> Participant.of(name)
                        .orElseThrow(() -> Problem.invalid("INVALID_DECLARATION", "No such participating service")))
                .collect(Collectors.toSet());
        CheckpointSequence requested = new CheckpointSequence(checkpointSequence);
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, id);
            Optional<RestoreDeclaration> earlier = incident.declaration();
            if (earlier.isPresent()
                    && earlier.get().checkpoint().equals(requested)
                    && earlier.get().restored().equals(restored)
                    && earlier.get().scopes().equals(declaredScopes)) {
                return IncidentView.of(incident);
            }
            RecoveryIncident declared = incident.declareRestore(
                    requested,
                    restored,
                    declaredScopes,
                    checkpoints.registeredAt(requested),
                    checkpoints.newestStatingScopes(),
                    head);
            // Written first: the database allows a declaration only while the head is fenced.
            incidents.keepDeclaration(declared);
            enter(declared, actor);
            return IncidentView.of(declared);
        });
    }

    /**
     * Takes the one step that leads to the requested phase, if its guard holds. Asking for the phase
     * that the incident is in changes nothing.
     */
    public IncidentView advance(UUID id, String target, String actor) {
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, id);
            if (incident.phase().name().equals(target)) {
                return IncidentView.of(incident);
            }
            RecoveryIncident next;
            if (RecoveryPhase.REASSERTING.name().equals(target)) {
                next = incident.startReassertion(acknowledgements.reported(id, GateReport.GatePhase.REASSERTING));
            } else if (RecoveryPhase.RECONCILING.name().equals(target)) {
                next = incident.startReconciliation(evidence.summary(id));
            } else if (RecoveryPhase.AWAITING_AUTHORIZATION.name().equals(target)) {
                // The newest entry before the freeze is what the approvals will name.
                next = incident.freeze(evidence.summary(id), log.latest());
                incidents.keepFreeze(next);
            } else {
                throw Problem.conflict("RECOVERY_PHASE_BLOCKED", "No operator step leads to that phase");
            }
            enter(next, actor);
            return IncidentView.of(next);
        });
    }

    /** The current incident as it stands, with the checkpoint that it declared to restore. */
    public IncidentView incident(UUID id) {
        return transaction.call(() -> IncidentView.of(context.current(context.lockedHead(), id)));
    }

    /** The head, for an operator. */
    public ControlState state() {
        return transaction.call(() -> ControlState.of(context.lockedHead(), log.latest()));
    }

    /**
     * What the authorities sign, once the evidence is frozen. The statements are read and parsed here, because an
     * authority recomputes the digest from them; the document is built from the statements themselves and must equal
     * what the control plane froze from the summary. A summary that disagrees with its statements is refused, so a
     * runtime role that wrote a summary of its own cannot make an authority sign evidence that is not there.
     *
     * <p>The response is bounded: the statements are at most the bytes that an incident may keep (at most 256 MiB, the
     * ceiling of that limit, 64 MiB by default), in Base64 a third more, and the document that the digest covers
     * has a line for each run and a digest for each other kind, so it stays small beside the statements. It is
     * refused with {@code BINDING_TOO_LARGE} (409) when more is kept than the configured limit allows.
     */
    public IncidentBinding binding(UUID id) {
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, id);
            EvidenceFreeze freeze = incident.freeze()
                    .orElseThrow(() -> Problem.conflict("EVIDENCE_INCOMPLETE", "The evidence is not frozen"));
            RestoreDeclaration declared = incident.declared();
            // The response holds every statement in Base64, so its size is bounded by what an incident may keep. The
            // kept bytes are read from the summary, before any statement is read. They exceed the limit only if the
            // limit was lowered after the evidence was kept: the response is then refused, never cut short.
            long kept = evidence.usage(id, null).bytes();
            if (kept > limits.maxBytesPerIncident()) {
                throw Problem.conflict(
                        "BINDING_TOO_LARGE",
                        "The incident keeps " + kept + " bytes of evidence and the limit is "
                                + limits.maxBytesPerIncident() + ": the binding is not served");
            }
            List<SubmittedEvidence> statements = evidence.statements(id);
            AtomicLong position = new AtomicLong();
            EvidenceSet plain = new EvidenceSet(statements.stream()
                    .map(statement -> EvidenceEntry.of(statement, position.incrementAndGet()))
                    .toList());
            EvidenceSet items = plain.withLifts(evidence.lifts(id));
            String document = items.document(id, incident.epoch(), declared, freeze.controlHead());
            if (!freeze.digest().equals(Digests.sha256Hex(document))) {
                throw Problem.conflict(
                        "EVIDENCE_INCOMPLETE", "The kept statements do not give the digest that was frozen");
            }
            return new IncidentBinding(
                    head.identity().environment(),
                    head.identity().deployment(),
                    id.toString(),
                    incident.epoch().value(),
                    declared.checkpoint().value(),
                    declared.checkpointDigest(),
                    freeze.digest(),
                    freeze.controlHead(),
                    head.trustVersion(),
                    document,
                    statements.stream()
                            .map(statement -> new IncidentBinding.Item(
                                    statement.item().kind().name(),
                                    statement.item().key(),
                                    statement.digest(),
                                    Base64.getEncoder()
                                            .encodeToString(
                                                    statement.statement().bytes())))
                            .toList());
        });
    }

    private void enter(RecoveryIncident incident, String actor) {
        long sequence = log.enter(
                "PHASE_" + incident.phase().name(),
                LogEntries.of(
                        "phase",
                        LogEntries.field("incident", incident.id()),
                        LogEntries.field("epoch", incident.epoch().value()),
                        LogEntries.field("phase", incident.phase().name()),
                        LogEntries.field(
                                "checkpoint-sequence",
                                incident.declaration()
                                        .map(declared -> Long.toString(
                                                declared.checkpoint().value()))
                                        .orElse(RestoreDeclaration.ABSENT)),
                        LogEntries.field(
                                "evidence-digest",
                                incident.freeze().map(EvidenceFreeze::digest).orElse(RestoreDeclaration.ABSENT))),
                actor);
        heads.move(incident.phase(), sequence);
    }
}
