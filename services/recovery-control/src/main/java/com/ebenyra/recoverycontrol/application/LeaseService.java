package com.ebenyra.recoverycontrol.application;

import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.LeaseStatement;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.ApprovalPolicy;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.FenceTiming;
import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.KeptApproval;
import com.ebenyra.recoverycontrol.domain.LeaseDecision;
import com.ebenyra.recoverycontrol.domain.RecoveryPhase;
import com.ebenyra.recoverycontrol.domain.ReopeningRecord;
import com.ebenyra.recoverycontrol.domain.RestoreDeclaration;
import com.ebenyra.recoverycontrol.domain.SignedApproval;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Answers a service with the signed state. Without a usable state key there is no answer, so the
 * service is left without a lease; nothing about the recovery changes because of that.
 */
public class LeaseService {

    private final RecoveryContext context;
    private final CurrentAuthorities authorities;
    private final Approvals approvals;
    private final Incidents incidents;
    private final ControlHeads heads;
    private final ControlLog log;
    private final Watermarks watermarks;
    private final GateAcknowledgements acknowledgements;
    private final StateSigner signer;
    private final ControlClock clock;
    private final FenceTiming timing;
    private final UnitOfWork transaction;

    public LeaseService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            Approvals approvals,
            Incidents incidents,
            ControlHeads heads,
            ControlLog log,
            Watermarks watermarks,
            GateAcknowledgements acknowledgements,
            StateSigner signer,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction) {
        this.context = context;
        this.authorities = authorities;
        this.approvals = approvals;
        this.incidents = incidents;
        this.heads = heads;
        this.log = log;
        this.watermarks = watermarks;
        this.acknowledgements = acknowledgements;
        this.signer = signer;
        this.clock = clock;
        this.timing = timing;
        this.transaction = transaction;
    }

    /** The signature is made after the transaction, because a signer may be a remote system. */
    public SignedLease issue(GateReport report) {
        if (!signer.available()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "No state signing key is available", true);
        }
        State state = transaction.call(() -> state(report));
        byte[] statement = state.statement().bytes();
        return new SignedLease(
                Base64.getEncoder().encodeToString(statement), signer.sign(statement), state.reopening());
    }

    private record State(LeaseStatement statement, SignedLease.Reopening reopening) {}

    private State state(GateReport report) {
        ControlHead head = context.lockedHead();
        Instant now = clock.now();
        long floorEpoch = head.epoch().value();
        watermarks.observe(report.service(), floorEpoch, LeaseDecision.watermarkEvidence(head, report), now);
        long floor = watermarks.floor(report.service(), floorEpoch);
        if (LeaseDecision.acknowledgement(head, report).isPresent()) {
            acknowledgements.keep(head.incident().orElseThrow(Problem::notFound), report, now);
        }
        boolean intake = head.intake() || openIntakeWhenOwnersAreOpen(head);
        List<SignedApproval> opened = openedBy(head);
        // Approvals expire at the reopening, not at the lease: the time travels inside the signed state.
        ReopeningRecord reopening = opened.isEmpty()
                ? null
                : incidents
                        .reopening(head.incident().orElseThrow())
                        .orElseThrow(() -> new Problem(
                                ErrorKind.UNAVAILABLE,
                                "RECOVERY_FENCE_UNAVAILABLE",
                                "An open epoch has no recorded reopening",
                                true));
        LeaseStatement statement = new LeaseStatement(
                head.identity().environment(),
                head.identity().deployment(),
                report.service().code(),
                report.challenge(),
                now.truncatedTo(ChronoUnit.MILLIS).toString(),
                timing.leaseTtl().toMillis(),
                head.epoch().value(),
                head.phase().name(),
                intake,
                head.incident().map(UUID::toString).orElse(RestoreDeclaration.ABSENT),
                restoredCheckpoint(head),
                log.latest().text(),
                head.trustVersion(),
                opened.isEmpty()
                        ? RestoreDeclaration.ABSENT
                        : ApprovalPolicy.digestOf(opened.stream()
                                .map(approval -> approval.statement().digest())
                                .toList()),
                reopening == null
                        ? RestoreDeclaration.ABSENT
                        : reopening.at().truncatedTo(ChronoUnit.SECONDS).toString(),
                reopening == null ? 0 : reopening.logSequence(),
                floorEpoch,
                floor);
        return new State(statement, opened.isEmpty() ? null : proof(opened));
    }

    /** The consumed approvals of the open epoch. Without both there is no proof that it opened. */
    private List<SignedApproval> openedBy(ControlHead head) {
        if (head.phase() != RecoveryPhase.OPEN || head.incident().isEmpty()) {
            return List.of();
        }
        List<SignedApproval> consumed = approvals.consumed(head.incident().get()).stream()
                .map(KeptApproval::approval)
                .toList();
        return consumed.size() == 2 ? consumed : List.of();
    }

    private SignedLease.Reopening proof(List<SignedApproval> opened) {
        return new SignedLease.Reopening(
                authorities.signedTrust(opened.getFirst().statement().trustVersion()),
                opened.stream()
                        .map(approval -> new SignedLease.Approval(
                                Base64.getEncoder()
                                        .encodeToString(
                                                approval.statement().statement().bytes()),
                                approval.signature()))
                        .toList());
    }

    private boolean openIntakeWhenOwnersAreOpen(ControlHead head) {
        if (head.incident().isEmpty()
                || !LeaseDecision.opensIntake(
                        head, acknowledgements.reported(head.incident().get(), GateReport.GatePhase.OPEN))) {
            return false;
        }
        long sequence = log.enter(
                "INTAKE_OPENED",
                LogEntries.of(
                        "intake",
                        LogEntries.field("incident", head.incident().get()),
                        LogEntries.field("epoch", head.epoch().value())),
                "control-plane");
        heads.openIntake(sequence);
        return true;
    }

    private long restoredCheckpoint(ControlHead head) {
        return head.incident()
                .flatMap(id -> context.read(id, head.phase()).declaration())
                .map(declared -> declared.checkpoint().value())
                .orElse(0L);
    }
}
