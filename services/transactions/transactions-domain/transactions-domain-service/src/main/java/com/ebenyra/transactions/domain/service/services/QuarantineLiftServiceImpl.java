package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.LiftVerifier;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.core.entities.QuarantineLift;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import com.ebenyra.transactions.domain.service.dto.response.LiftReport;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineStatus;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.QuarantineLifts;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineLiftService;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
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
 * <p>The new write runs under LIFT admission, which is the first database action of its transaction and returns the
 * context it was granted under. The epoch and incident of the lease are read before only to refuse the ordinary case
 * early; the lift is recorded only if the admitted context equals the incident and epoch that the two authorities
 * signed.
 *
 * <p>The record is written first and then stated to the control plane, which refuses to freeze the evidence of an
 * incident while an authorized lift is not stated as applied. An interruption between the two is repaired by the same
 * call again: a lift that is already recorded is not recorded twice, and it is judged at the time it was recorded.
 */
public class QuarantineLiftServiceImpl implements QuarantineLiftService {

    /** What this service trusts about approvals: from its own configuration, never from a database. */
    public record Trust(ReopeningVerifier.Policy policy, String stateKey) {}

    private final Quarantines quarantines;
    private final QuarantineLifts lifts;
    private final MoneyOperations operations;
    private final Reservations reservations;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate gate;
    private final UnitOfWork transaction;
    private final Trust trust;
    private final Clock clock;

    public QuarantineLiftServiceImpl(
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

    @Override
    public Optional<QuarantineStatus> status(String findingId, Scope scope) {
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
            return Optional.of(lift.isPresent() ? QuarantineStatus.LIFTED : QuarantineStatus.ACTIVE);
        }));
    }

    @Override
    public LiftReport lift(UUID incidentId, String findingId, Scope scope, LiftProof proof) {
        // Everything up to the write is ADVISORY: it refuses the ordinary case early and cheaply, and it proves
        // nothing, because the lease, the incident and the gate can change before the write is admitted. What
        // authorizes a new lift is the context that admission itself returns, compared inside the transaction.
        RecoveryIncidents.require(gate, incidentId);
        long epoch = gate.currentEpoch();
        String scopeText = scope.tenantId() + "." + scope.bookId();
        Optional<Instant> earlier = transaction.readOnly(() -> lifts.recordedAt(findingId));
        // A lift that is already recorded is judged when it was recorded: its approvals may have expired since.
        Instant at = earlier.orElseGet(clock::instant);
        LiftVerifier.Verified verified = LiftVerifier.verify(statement(proof), trust.policy(), trust.stateKey(), at);
        LiftStatements.Request request = verified.request();
        if (!request.incident().equals(incidentId.toString())
                || request.epoch() != epoch
                || !request.findingId().equals(findingId)
                || !request.scope().equals(scopeText)) {
            throw Problem.conflict(
                    "LIFT_MISMATCH", "The lift is for another incident, epoch, finding or scope than this call");
        }
        // The stored epoch and incident are those of the signed request, which the admitted context must equal.
        QuarantineLift lift = new QuarantineLift(
                findingId,
                incidentId,
                request.epoch(),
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
        // A replay writes nothing and needs no admission. Anything else is written under LIFT admission.
        Optional<Boolean> replayed =
                earlier.isPresent() ? transaction.readOnly(() -> replay(lift, request)) : Optional.empty();
        boolean recorded = replayed.orElseGet(() -> transaction.admittedWith(
                AdmissionMode.LIFT, context -> write(context, incidentId, lift, request, scope)));
        boolean stated = state(lift, verified);
        if (!stated) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "LIFT_NOT_STATED",
                    "The lift is recorded here and the control plane did not keep that it was applied; state it again"
                            + " by calling again",
                    true);
        }
        return new LiftReport(findingId, QuarantineStatus.LIFTED.name(), recorded, true);
    }

    /** The proof as the verification reads it: the same values, unchanged and unjudged. */
    private static LiftVerifier.Proof statement(LiftProof proof) {
        if (proof == null) {
            return null;
        }
        return new LiftVerifier.Proof(
                proof.trustDocument(),
                proof.technicalRootKey(),
                proof.technicalSignature(),
                proof.financialRootKey(),
                proof.financialSignature(),
                proof.approvals().stream()
                        .map(approval -> new ReopeningVerifier.Approval(approval.statement(), approval.signature()))
                        .toList(),
                proof.authorization(),
                proof.authorizationSignature());
    }

    /**
     * The answer for a lift that is already recorded: the same request is not recorded twice and another request is a
     * conflict. Empty when the record cannot be found, which sends the call to the admitted write.
     */
    private Optional<Boolean> replay(QuarantineLift lift, LiftStatements.Request request) {
        Quarantine quarantine = held(lift.findingId());
        requireSame(quarantine, request);
        return lifts.find(lift.findingId()).map(kept -> {
            requireSameRequest(kept, lift);
            return false;
        });
    }

    /**
     * The new write, in the transaction that admission opened. Its first act is to require that what was admitted is
     * what was authorized: the incident of the call and of the signed request, and the epoch of the signed request.
     * A difference rolls back with nothing written.
     */
    private boolean write(
            AdmittedContext context,
            UUID incidentId,
            QuarantineLift lift,
            LiftStatements.Request request,
            Scope scope) {
        RecoveryIncidents.require(context, incidentId);
        if (!request.incident().equals(context.incident()) || request.epoch() != context.epoch()) {
            throw Problem.conflict(
                    "LIFT_MISMATCH", "The lift is for another incident or epoch than the one it was admitted under");
        }
        Quarantine quarantine = held(lift.findingId());
        requireSame(quarantine, request);
        Optional<QuarantineLift> kept = lifts.find(lift.findingId());
        if (kept.isPresent()) {
            // A concurrent request recorded it first.
            requireSameRequest(kept.get(), lift);
            return false;
        }
        Optional<MoneyOperation> operation = operations.find(quarantine.expectedOperation());
        Optional<Reservation> stake =
                operation.flatMap(completed -> quarantine.category() == Quarantine.Category.RESERVATION
                        ? reservations.find(completed.scope(), completed.caller(), quarantine.subject())
                        : Optional.empty());
        quarantine.requireResolvedBy(operation, stake, scope);
        return lifts.add(lift);
    }

    private Quarantine held(String findingId) {
        return quarantines
                .find(findingId)
                .orElseThrow(() ->
                        Problem.conflict("QUARANTINE_NOT_APPLIED", "This service holds no quarantine of that finding"));
    }

    private static void requireSameRequest(QuarantineLift kept, QuarantineLift lift) {
        if (!kept.liftRequestDigest().equals(lift.liftRequestDigest())) {
            throw Problem.conflict("LIFT_CONFLICT", "The quarantine was lifted by another request");
        }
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
