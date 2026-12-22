package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.IncidentEvidence;
import com.ebenyra.recoverycontrol.application.port.Lifts;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import com.ebenyra.recoverycontrol.domain.ApprovalContext;
import com.ebenyra.recoverycontrol.domain.ApprovalPolicy;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.EvidenceItem;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import com.ebenyra.recoverycontrol.domain.KeptLiftApproval;
import com.ebenyra.recoverycontrol.domain.LiftDecision;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.SignedLiftApproval;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The governed lift of a quarantine (ADR-021), on the side of the control plane. A lift is requested by an operator,
 * approved by one technical and one financial authority, authorized with the state key and then applied by
 * Transactions, which states that it did.
 *
 * <p>The request is built here from the evidence that the control plane kept, never from what a caller says, so that
 * the authorities sign what was verified. It rests on a later run of the scope of the quarantine that passed and
 * that is still the newest, with nothing outstanding. A lift is requested, approved and authorized only while the
 * current incident reconciles, which may be an incident later than the one that made the quarantine. Everything is
 * decided under the lock of the control head, so concurrent approvals are taken one at a time.
 *
 * <p>An authorized lift that Transactions did not state as applied keeps the incident from being frozen: the
 * interruption between the authorization and the application is not left to chance.
 */
public class LiftService {

    private final RecoveryContext context;
    private final CurrentAuthorities authorities;
    private final RefusalAudit audit;
    private final Lifts lifts;
    private final IncidentEvidence evidence;
    private final ControlLog log;
    private final StateSigner signer;
    private final ControlClock clock;
    private final UnitOfWork transaction;

    public LiftService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            RefusalAudit audit,
            Lifts lifts,
            IncidentEvidence evidence,
            ControlLog log,
            StateSigner signer,
            ControlClock clock,
            UnitOfWork transaction) {
        this.context = context;
        this.authorities = authorities;
        this.audit = audit;
        this.lifts = lifts;
        this.evidence = evidence;
        this.log = log;
        this.signer = signer;
        this.clock = clock;
        this.transaction = transaction;
    }

    /**
     * What an authority is shown before it signs.
     *
     * @param request the exact canonical statement whose SHA-256 is {@code requestDigest}
     * @param current whether the evidence still gives exactly this request; a later run makes it stale
     * @param authorized whether the lift was authorized, in which case {@code approvals} no longer matter
     */
    public record Binding(
            String requestDigest,
            String request,
            boolean current,
            int trustVersion,
            List<String> approvals,
            boolean authorized) {

        public Binding {
            approvals = List.copyOf(approvals);
        }
    }

    // ------------------------------------------------------------------------------------------------ request

    /**
     * Builds the request from the evidence, or returns the one that was built. An identical request returns the first
     * record; a request whose basis moved is appended as a new one, and the approvals of the old one count for
     * nothing. A quarantine that was lifted, or authorized to be, never gets another request.
     */
    public Binding request(UUID incidentId, String findingId, String actor) {
        return audit.audited(
                "LIFT_REFUSED",
                incidentId + ":" + findingId,
                "-",
                actor,
                () -> transaction.call(() -> {
                    ControlHead head = context.lockedHead();
                    RecoveryIncident incident = context.current(head, incidentId);
                    Optional<Lifts.Authorized> existing = lifts.authorizationOf(findingId);
                    if (existing.isPresent()) {
                        return authorizedBinding(incidentId, existing.get(), head);
                    }
                    Optional<LiftStatements.Request> stored = lifts.latestRequest(incidentId, findingId);
                    LiftStatements.Request derived = derive(
                            incident,
                            head,
                            findingId,
                            stored.map(LiftStatements.Request::controlHead)
                                    .orElseGet(() -> log.latest().text()));
                    if (stored.isPresent() && stored.get().equals(derived)) {
                        return binding(stored.get(), true, head);
                    }
                    if (stored.isPresent()) {
                        derived = derive(incident, head, findingId, log.latest().text());
                    }
                    long sequence = log.enter(
                            "LIFT_REQUESTED",
                            LogEntries.of(
                                    "lift-request",
                                    LogEntries.field("incident", incidentId),
                                    LogEntries.field("finding-id", findingId),
                                    LogEntries.field("lift-request", derived.digest())),
                            actor);
                    lifts.keepRequest(derived, sequence);
                    return binding(derived, true, head);
                }));
    }

    /** What the authorities sign now. Read only: it builds nothing and keeps nothing. */
    public Binding binding(UUID incidentId, String findingId) {
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, incidentId);
            Optional<Lifts.Authorized> existing = lifts.authorizationOf(findingId);
            if (existing.isPresent()) {
                return authorizedBinding(incidentId, existing.get(), head);
            }
            LiftStatements.Request stored =
                    lifts.latestRequest(incidentId, findingId).orElseThrow(Problem::notFound);
            boolean current;
            try {
                current = stored.equals(derive(incident, head, findingId, stored.controlHead()));
            } catch (Problem stale) {
                current = false;
            }
            return binding(stored, current, head);
        });
    }

    private Binding authorizedBinding(UUID incidentId, Lifts.Authorized existing, ControlHead head) {
        if (!existing.statement().incident().equals(incidentId.toString())) {
            throw Problem.conflict("LIFT_CONFLICT", "This quarantine was lifted in another incident");
        }
        LiftStatements.Request first =
                lifts.request(existing.statement().liftRequest()).orElseThrow();
        return binding(first, true, head, true);
    }

    private Binding binding(LiftStatements.Request request, boolean current, ControlHead head) {
        return binding(
                request,
                current,
                head,
                lifts.authorizationOf(request.findingId()).isPresent());
    }

    private Binding binding(LiftStatements.Request request, boolean current, ControlHead head, boolean authorized) {
        List<String> approvals = lifts.approvals(request.digest()).stream()
                .map(kept -> kept.approval().statement().role() + ":"
                        + kept.approval().statement().digest())
                .toList();
        return new Binding(request.digest(), request.text(), current, head.trustVersion(), approvals, authorized);
    }

    /**
     * The request that the evidence gives now for a finding. It refuses a quarantine that is not kept, not applied, of
     * a legacy record, or whose scope has no run that can show it resolved.
     */
    private LiftStatements.Request derive(
            RecoveryIncident incident, ControlHead head, String findingId, String controlHead) {
        if (incident.phase() != RecoveryPhase.RECONCILING) {
            throw Problem.conflict(
                    "RECOVERY_PHASE_BLOCKED", "A quarantine is lifted only while the incident reconciles");
        }
        IncidentEvidence.KeptQuarantine kept = evidence.keptQuarantine(findingId)
                .orElseThrow(() -> Problem.conflict(
                        "QUARANTINE_NOT_KEPT", "The control plane kept no quarantine of that finding"));
        IncidentEvidence.Applied applied = kept.applied()
                .orElseThrow(() -> Problem.conflict(
                        "QUARANTINE_NOT_APPLIED",
                        "Transactions never stated that it applied this quarantine, so it is not lifted"));
        EvidenceItem.Quarantine quarantine = kept.quarantine();
        if (quarantine.category().equals("LEGACY")) {
            throw Problem.conflict(
                    "LIFT_NOT_ALLOWED", "The intent of a legacy record cannot be verified, so its quarantine stays");
        }
        EvidenceSet summary = evidence.summary(incident.id());
        long after = kept.incident().equals(incident.id()) ? applied.logSequence() : 0;
        EvidenceItem.Run basis = summary.liftBasis(quarantine.scope(), incident.declared(), incident.epoch(), after);
        LiftStatements.Request request = new LiftStatements.Request(
                head.identity().environment(),
                head.identity().deployment(),
                incident.id().toString(),
                incident.epoch().value(),
                kept.incident().toString(),
                kept.epoch(),
                findingId,
                quarantine.scope(),
                quarantine.category(),
                quarantine.subject(),
                quarantine.expectedOperation(),
                quarantine.intentHash(),
                quarantine.proposal(),
                applied.digest(),
                LiftStatements.ORIGINAL_INTENT_RESOLVED,
                basis.runId(),
                basis.runSequence(),
                basis.runDigest(),
                basis.checkpoint().value(),
                controlHead);
        // What cannot be stated as a lift is refused now, and not when it is read back.
        try {
            LiftStatements.Request.parse(request.bytes());
        } catch (Problem malformed) {
            throw Problem.conflict(
                    "LIFT_NOT_ALLOWED", "The quarantine cannot be stated as a lift: " + malformed.getMessage());
        }
        return request;
    }

    // ----------------------------------------------------------------------------------------------- approval

    /**
     * Takes in the approval of one authority. The signature is the authorization: the caller's permission only lets
     * it be submitted. Submitting never authorizes.
     */
    public ApprovalReceipt approve(
            UUID incidentId, String findingId, byte[] statement, String signature, String actor) {
        return audit.audited(
                "LIFT_APPROVAL_REFUSED", incidentId + ":" + findingId, Digests.sha256Hex(statement), actor, () -> {
                    LiftStatements.Approval parsed = LiftStatements.Approval.parse(statement);
                    SignedLiftApproval submitted = new SignedLiftApproval(parsed, signature);
                    return transaction.call(() -> keep(incidentId, findingId, submitted, actor));
                });
    }

    private ApprovalReceipt keep(UUID incidentId, String findingId, SignedLiftApproval submitted, String actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        LiftStatements.Approval statement = submitted.statement();
        if (!statement.request().incident().equals(incidentId.toString())
                || !statement.request().findingId().equals(findingId)) {
            throw Problem.invalid("INVALID_REQUEST", "The approval is for another incident or finding");
        }
        if (lifts.authorizationOf(findingId).isPresent()) {
            throw Problem.conflict("LIFT_CONFLICT", "This lift was authorized already");
        }
        LiftStatements.Request stored = lifts.request(statement.requestDigest())
                .orElseThrow(
                        () -> Problem.conflict("LIFT_REQUEST_UNKNOWN", "The control plane built no such lift request"));
        if (lifts.nonceUsed(statement.nonce())) {
            throw Problem.conflict("APPROVAL_REPLAYED", "The nonce of this approval was used before");
        }
        LiftStatements.Request expected = derive(incident, head, findingId, stored.controlHead());
        ApprovalContext current = authorities.context(head, incident);
        ApprovalPolicy.requireValidLift(submitted, expected, current);
        for (KeptLiftApproval waiting : lifts.approvals(stored.digest())) {
            if (!waiting.approval().statement().role().equals(statement.role())) {
                continue;
            }
            boolean counts;
            try {
                ApprovalPolicy.requireValidLift(waiting.approval(), expected, current);
                counts = true;
            } catch (Problem noLongerValid) {
                counts = false;
            }
            if (counts) {
                throw Problem.conflict(
                        "APPROVAL_ALREADY_PENDING", "A valid approval of this authority is already pending");
            }
        }
        KeptLiftApproval kept = new KeptLiftApproval(UUID.randomUUID(), submitted);
        long sequence = log.enter("LIFT_APPROVAL_SUBMITTED", statement.bytes(), actor);
        lifts.keepApproval(kept, sequence);
        return new ApprovalReceipt(kept.id().toString(), statement.role(), statement.digest(), "PENDING");
    }

    // --------------------------------------------------------------------------------------------- authorize

    /**
     * Decides that two valid approvals exist, signs that with the state key and returns what Transactions verifies
     * again for itself. Repeating it returns the first authorization. It lifts nothing: only Transactions does.
     */
    public LiftVerifier.Proof authorize(UUID incidentId, String findingId, String actor) {
        return audit.audited(
                "LIFT_AUTHORIZATION_REFUSED",
                incidentId + ":" + findingId,
                "-",
                actor,
                () -> transaction.call(() -> decide(incidentId, findingId, actor)));
    }

    private LiftVerifier.Proof decide(UUID incidentId, String findingId, String actor) {
        ControlHead head = context.lockedHead();
        RecoveryIncident incident = context.current(head, incidentId);
        Optional<Lifts.Authorized> existing = lifts.authorizationOf(findingId);
        if (existing.isPresent()) {
            if (!existing.get().statement().incident().equals(incidentId.toString())) {
                throw Problem.conflict("LIFT_CONFLICT", "This quarantine was lifted in another incident");
            }
            return proof(existing.get());
        }
        if (!signer.available()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "No state signing key is available", true);
        }
        LiftStatements.Request stored = lifts.latestRequest(incidentId, findingId)
                .orElseThrow(() -> Problem.conflict("LIFT_REQUEST_UNKNOWN", "No lift of this finding was requested"));
        LiftStatements.Request expected = derive(incident, head, findingId, stored.controlHead());
        if (!expected.equals(stored)) {
            throw Problem.conflict("LIFT_REQUEST_STALE", "The evidence no longer gives the request that was approved");
        }
        ApprovalContext current = authorities.context(head, incident);
        List<SignedLiftApproval> counting = new ArrayList<>();
        for (KeptLiftApproval kept : lifts.approvals(stored.digest())) {
            try {
                ApprovalPolicy.requireValidLift(kept.approval(), expected, current);
                counting.add(kept.approval());
            } catch (Problem noLongerValid) {
                // An approval that no longer counts is not one of the two.
            }
        }
        LiftDecision decision = ApprovalPolicy.authorizeLift(counting, expected, current);
        // A time in a signed statement is to the second.
        Instant now = clock.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        byte[] bytes = LiftStatements.Authorization.bytes(
                expected.environment(),
                expected.deployment(),
                expected.incident(),
                expected.epoch(),
                findingId,
                decision.requestDigest(),
                decision.approvalsDigest(),
                decision.technicalDigest(),
                decision.financialDigest(),
                decision.trustVersion(),
                now);
        Lifts.Authorized authorized =
                new Lifts.Authorized(LiftStatements.Authorization.parse(bytes), signer.sign(bytes), null);
        long sequence = log.enter(
                "LIFT_AUTHORIZED",
                LogEntries.of(
                        "lift",
                        LogEntries.field("incident", incidentId),
                        LogEntries.field("finding-id", findingId),
                        LogEntries.field("lift-request", decision.requestDigest()),
                        LogEntries.field("authorization", authorized.statement().digest())),
                actor);
        lifts.keepAuthorization(authorized, sequence);
        return proof(authorized);
    }

    private LiftVerifier.Proof proof(Lifts.Authorized authorized) {
        LiftStatements.Authorization statement = authorized.statement();
        SignedTrustDocument trust = authorities.signedTrust((int) statement.trustVersion());
        List<ReopeningVerifier.Approval> approvals = lifts.approvals(statement.liftRequest()).stream()
                .filter(kept -> kept.approval().statement().digest().equals(statement.technical())
                        || kept.approval().statement().digest().equals(statement.financial()))
                .map(kept -> new ReopeningVerifier.Approval(
                        Base64.getEncoder()
                                .encodeToString(kept.approval().statement().bytes()),
                        kept.approval().signature()))
                .toList();
        return new LiftVerifier.Proof(
                trust.document(),
                trust.technicalRootKey(),
                trust.technicalSignature(),
                trust.financialRootKey(),
                trust.financialSignature(),
                approvals,
                Base64.getEncoder().encodeToString(statement.bytes()),
                authorized.signature());
    }

    // ------------------------------------------------------------------------------------------------ applied

    /**
     * Keeps that Transactions recorded the lift in its own database. Only the statement of the very authorization is
     * kept; stating it again changes nothing.
     *
     * @return the receipt of the evidence endpoint, so that Transactions needs no other call
     */
    public EvidenceService.Receipt recordApplied(UUID incidentId, byte[] statement, Actor actor) {
        if (!actor.has(RecoveryPermissions.EVIDENCE) || !"transactions".equals(actor.name())) {
            throw Problem.forbidden();
        }
        LiftStatements.Applied applied = LiftStatements.Applied.parse(statement);
        return transaction.call(() -> {
            ControlHead head = context.lockedHead();
            RecoveryIncident incident = context.current(head, incidentId);
            Lifts.Authorized authorized = lifts.authorizationOf(applied.findingId())
                    .orElseThrow(
                            () -> Problem.conflict("LIFT_NOT_AUTHORIZED", "No lift of that finding was authorized"));
            if (!applied.incident().equals(incidentId.toString())
                    || applied.epoch() != incident.epoch().value()
                    || !authorized.statement().incident().equals(applied.incident())
                    || !authorized.statement().liftRequest().equals(applied.liftRequest())
                    || !authorized.statement().digest().equals(applied.authorization())) {
                throw Problem.conflict(
                        "LIFT_APPLIED_MISMATCH", "The statement is not for the lift that the control plane authorized");
            }
            if (authorized.applied()) {
                if (!authorized.appliedDigest().equals(applied.digest())) {
                    throw Problem.conflict("EVIDENCE_CONFLICT", "Another statement of the application is kept");
                }
                return receipt(applied, incident.phase());
            }
            long sequence = log.enter("LIFT_APPLIED", statement, actor.name());
            lifts.markApplied(incidentId, applied.findingId(), applied.digest(), sequence);
            return receipt(applied, incident.phase());
        });
    }

    private static EvidenceService.Receipt receipt(LiftStatements.Applied applied, RecoveryPhase phase) {
        return new EvidenceService.Receipt("LIFT", applied.findingId(), applied.digest(), phase.name());
    }
}
