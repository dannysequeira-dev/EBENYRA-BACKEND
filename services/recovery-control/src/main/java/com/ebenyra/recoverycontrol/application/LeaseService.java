package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.LeaseStatement;
import com.ebenyra.recoverycontrol.application.port.Approvals;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.Incidents;
import com.ebenyra.recoverycontrol.application.port.RegressionMetrics;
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
import com.ebenyra.recoverycontrol.domain.WatermarkRegression;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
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
    private final RegressionMetrics regressions;
    private final StateSigner signer;
    private final ControlClock clock;
    private final FenceTiming timing;
    private final UnitOfWork transaction;
    private final Guard guard;

    public LeaseService(
            RecoveryContext context,
            CurrentAuthorities authorities,
            Approvals approvals,
            Incidents incidents,
            ControlHeads heads,
            ControlLog log,
            Watermarks watermarks,
            GateAcknowledgements acknowledgements,
            RegressionMetrics regressions,
            StateSigner signer,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction,
            Guard guard) {
        this.context = context;
        this.authorities = authorities;
        this.approvals = approvals;
        this.incidents = incidents;
        this.heads = heads;
        this.log = log;
        this.watermarks = watermarks;
        this.acknowledgements = acknowledgements;
        this.regressions = regressions;
        this.signer = signer;
        this.clock = clock;
        this.timing = timing;
        this.transaction = transaction;
        this.guard = guard;
    }

    /**
     * Called with the state that is about to be signed, after the transaction and before the signature. It may refuse:
     * the anchor of control head commitments (ADR-023) refuses an opening that it could not anchor, and every lease
     * when it detected that this control plane was restored.
     */
    @FunctionalInterface
    public interface Guard {
        void beforeSigning(LeaseStatement statement);
    }

    /** The signature is made after the transaction, because a signer may be a remote system. */
    public SignedLease issue(GateReport report) {
        if (!signer.available()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "No state signing key is available", true);
        }
        State state = transaction.call(() -> state(report));
        if (state.regressed()) {
            // After the commit: the regression and its log entry are kept, the lease is not given.
            regressions.refused(report.service());
            throw Problem.conflict(
                    REGRESSION,
                    "The watermark of this service is behind the floor of the epoch; the service stays fenced");
        }
        guard.beforeSigning(state.statement());
        regressions.cleared(report.service());
        byte[] statement = state.statement().bytes();
        return new SignedLease(
                Base64.getEncoder().encodeToString(statement), signer.sign(statement), state.reopening());
    }

    /** The code of the refusal. A service that is given it fences itself and stays fenced. */
    public static final String REGRESSION = "RECOVERY_WATERMARK_REGRESSION";

    private record State(LeaseStatement statement, SignedLease.Reopening reopening, boolean regressed) {}

    private State state(GateReport report) {
        ControlHead head = context.lockedHead();
        Instant now = clock.now();
        long floorEpoch = head.epoch().value();
        long counted = LeaseDecision.watermarkEvidence(head, report);
        // Read before this report can raise it: the report is compared with what was signed earlier.
        long floorBefore = watermarks.floor(report.service(), floorEpoch);
        watermarks.observe(report.service(), floorEpoch, counted, now);
        if (regressed(report, floorEpoch, counted, floorBefore, now)) {
            return new State(null, null, true);
        }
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
        return new State(statement, opened.isEmpty() ? null : proof(opened), false);
    }

    /**
     * Whether the service is behind its floor in this epoch, which is kept: a counter that was set back
     * and then catches up with the floor stays refused until another epoch starts. No incident is started
     * (the control plane cannot tell a restore from a fault), so the people on call decide. Only a report
     * below the floor starts it: a restore within the last lease interval before the dump is not seen.
     * The control log gets the first report and then one entry per {@link WatermarkRegression#LOG_INTERVAL},
     * because a restored counter moves with every request and no two reports are the same.
     */
    private boolean regressed(GateReport report, long epoch, long counted, long floorBefore, Instant now) {
        Optional<Watermarks.Regression> known = watermarks.regression(report.service(), epoch);
        if (known.isEmpty() && !WatermarkRegression.below(counted, floorBefore)) {
            return false;
        }
        boolean entered =
                known.isEmpty() || WatermarkRegression.logDue(known.get().loggedAt(), now);
        if (entered) {
            log.enter(
                    "WATERMARK_REGRESSION",
                    LogEntries.of(
                            "watermark-regression",
                            LogEntries.field("service", report.service().code()),
                            LogEntries.field("epoch", epoch),
                            LogEntries.field("reported", report.watermark()),
                            LogEntries.field("floor", floorBefore)),
                    "control-plane");
        }
        watermarks.keepRegression(report.service(), epoch, report.watermark(), now, entered);
        return true;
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
