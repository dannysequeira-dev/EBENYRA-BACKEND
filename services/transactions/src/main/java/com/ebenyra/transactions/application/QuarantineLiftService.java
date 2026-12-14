package com.ebenyra.transactions.application;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.QuarantineLifts;
import com.ebenyra.transactions.application.port.Quarantines;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.application.port.Reservations;
import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.Quarantine;
import com.ebenyra.transactions.domain.QuarantineLift;
import com.ebenyra.transactions.domain.Reservation;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The governed lift of a quarantine (ADR-021). A lift is an append-only record of the closure of a quarantine. It
 * is recorded only when:
 *
 * <ol>
 *   <li>this service verified the two approvals and the authorization itself, against its own configured roots, its
 *       own minimum trust version and its own state key, and not on the word of the control plane;
 *   <li>the request names the incident and the epoch of the lease that it is made in, which is in the reconciliation
 *       phase (the admission mode LIFT), and the quarantine that this service holds, field by field;
 *   <li>the one operation that may complete the subject of the quarantine succeeded with exactly the recorded intent
 *       (checked here, and proved again by the database when the record is inserted).
 * </ol>
 *
 * <p>A lift moves no balance, creates no operation, releases no hold, settles no reservation and unfreezes no
 * wallet, and it does not touch {@link Quarantine#requireAllows}: it never authorizes a competing decision.
 *
 * <p>The record is written first and then stated to the control plane, which refuses to freeze the evidence of an
 * incident while an authorized lift is not stated as applied. An interruption between the two is repaired by the same
 * call again: a lift that is already recorded is not recorded twice, and it is judged at the time it was recorded.
 */
public class QuarantineLiftService {

    /** What this service trusts about approvals: from its own configuration, never from a database. */
    public record Trust(ReopeningVerifier.Policy policy, String stateKey) {}

    /**
     * @param status the reported status of the quarantine after the call
     * @param recorded false when the lift was already recorded
     */
    public record Report(String findingId, String status, boolean recorded, boolean applicationStated) {}

    private final Quarantines quarantines;
    private final QuarantineLifts lifts;
    private final MoneyOperations operations;
    private final Reservations reservations;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;
    private final Trust trust;
    private final Clock clock;

    public QuarantineLiftService(
            Quarantines quarantines,
            QuarantineLifts lifts,
            MoneyOperations operations,
            Reservations reservations,
            RecoveryControlEvidence evidence,
            AdmissionGate gate,
            UnitOfWork transaction,
            Trust trust,
            Clock clock) {
        this.quarantines = quarantines;
        this.lifts = lifts;
        this.operations = operations;
        this.reservations = reservations;
        this.evidence = evidence;
        this.gate = gate;
        this.transaction = transaction;
        this.trust = trust;
        this.clock = clock;
    }

    /**
     * The status of a quarantine as this service reports it; a lift changes this and nothing the guard reads.
     *
     * <p>The quarantine row carries no scope, so the scope is taken from what is authoritative: the recorded lift if there is
     * one, otherwise the scope of the operation that the quarantine expects. A caller that asks for another scope than that
     * gets nothing, as for a quarantine that does not exist. When no scope can be established (the expected operation is
     * not in this database, as for an operation that a restore made Transactions forget), nobody reads the status through
     * this call: a credential that covers every scope cannot hold the read permission (the platform refuses it), and an
     * identifier is never an authorization. The control plane and the database hold the record in that case.
     *
     * @param scope the scope that the credential of the caller covers and that it asks about
     */
    public Optional<QuarantineLift.Status> status(String findingId, Scope scope) {
        String wanted = scope.tenantId() + "." + scope.bookId();
        return transaction.readOnly(() -> quarantines.find(findingId).flatMap(quarantine -> {
            Optional<QuarantineLift> lift = lifts.find(findingId);
            Optional<String> known = lift.map(QuarantineLift::scope)
                    .or(() -> operations
                            .find(quarantine.expectedOperation())
                            .map(operation -> operation.scope().tenantId() + "."
                                    + operation.scope().bookId()));
            boolean allowed = known.map(wanted::equals).orElse(false);
            if (!allowed) {
                return Optional.empty();
            }
            return Optional.of(lift.isPresent() ? QuarantineLift.Status.LIFTED : QuarantineLift.Status.ACTIVE);
        }));
    }

    /**
     * @param scope the scope of the quarantine, which the credential of the caller must cover
     */
    public Report lift(UUID incidentId, String findingId, Scope scope, LiftVerifier.Proof proof) {
        RecoveryIncidents.require(gate, incidentId);
        long epoch = gate.currentEpoch();
        String scopeText = scope.tenantId() + "." + scope.bookId();
        Optional<Instant> earlier = transaction.readOnly(() -> lifts.recordedAt(findingId));
        // A lift that is already recorded is judged when it was recorded: its approvals may have expired since.
        Instant at = earlier.orElseGet(clock::instant);
        LiftVerifier.Verified verified = LiftVerifier.verify(proof, trust.policy(), trust.stateKey(), at);
        LiftStatements.Request request = verified.request();
        if (!request.incident().equals(incidentId.toString())
                || request.epoch() != epoch
                || !request.findingId().equals(findingId)
                || !request.scope().equals(scopeText)) {
            throw Problem.conflict(
                    "LIFT_MISMATCH", "The lift is for another incident, epoch, finding or scope than this call");
        }
        QuarantineLift lift = new QuarantineLift(
                findingId,
                incidentId,
                epoch,
                request.disposition(),
                scopeText,
                request.digest(),
                verified.authorizationDigest(),
                verified.approvalsDigest(),
                verified.technicalDigest(),
                verified.financialDigest(),
                request.basisRunDigest(),
                request.basisRunSequence(),
                verified.trustVersion());
        boolean recorded = transaction.call(() -> record(lift, request, scope));
        boolean stated = state(lift, verified);
        if (!stated) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "LIFT_NOT_STATED",
                    "The lift is recorded here and the control plane did not keep that it was applied; state it again"
                            + " by calling again",
                    true);
        }
        return new Report(findingId, QuarantineLift.Status.LIFTED.name(), recorded, true);
    }

    private boolean record(QuarantineLift lift, LiftStatements.Request request, Scope scope) {
        Quarantine quarantine = quarantines
                .find(lift.findingId())
                .orElseThrow(() ->
                        Problem.conflict("QUARANTINE_NOT_APPLIED", "This service holds no quarantine of that finding"));
        requireSame(quarantine, request);
        Optional<QuarantineLift> kept = lifts.find(lift.findingId());
        if (kept.isPresent()) {
            if (!kept.get().liftRequestDigest().equals(lift.liftRequestDigest())) {
                throw Problem.conflict("LIFT_CONFLICT", "The quarantine was lifted by another request");
            }
            return false;
        }
        Optional<MoneyOperation> operation = operations.find(quarantine.expectedOperation());
        Optional<Reservation> stake =
                operation.flatMap(completed -> quarantine.category() == Quarantine.Category.RESERVATION
                        ? reservations.find(completed.scope(), completed.caller(), quarantine.subject())
                        : Optional.empty());
        quarantine.requireResolvedBy(operation, stake, scope);
        return transaction.admittedCall(AdmissionMode.LIFT, () -> lifts.add(lift));
    }

    /** The request states every value of the quarantine that this service holds, so that no other one is lifted. */
    private static void requireSame(Quarantine quarantine, LiftStatements.Request request) {
        String proposal = Digests.sha256Hex(String.join(
                ":",
                quarantine.category().name(),
                quarantine.subject().toString(),
                quarantine.expectedOperation().toString(),
                quarantine.intentHash()));
        String applied = Digests.sha256Hex(RecoveryStatements.quarantineApplied(quarantine));
        if (!request.category().equals(quarantine.category().name())
                || !request.quarantineSubject().equals(quarantine.subject().toString())
                || !request.expectedOperation()
                        .equals(quarantine.expectedOperation().toString())
                || !request.intentHash().equals(quarantine.intentHash())
                || !request.quarantineIncident().equals(quarantine.incidentId().toString())
                || request.quarantineEpoch() != quarantine.epoch()
                || !request.quarantineProposal().equals(proposal)
                || !request.quarantineAppliedDigest().equals(applied)) {
            throw Problem.conflict(
                    "LIFT_MISMATCH", "The lift names another quarantine than the one this service holds");
        }
    }

    private boolean state(QuarantineLift lift, LiftVerifier.Verified verified) {
        return evidence.submit(
                        lift.liftIncidentId(),
                        LiftStatements.Applied.bytes(
                                lift.liftIncidentId().toString(),
                                lift.liftEpoch(),
                                lift.findingId(),
                                lift.liftRequestDigest(),
                                verified.authorizationDigest()))
                .kept();
    }
}
