package com.ebenyra.recoverycontrol.application;

import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.LeaseStatement;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.GateAcknowledgements;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import com.ebenyra.recoverycontrol.application.port.Watermarks;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.FenceTiming;
import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.LeaseDecision;
import com.ebenyra.recoverycontrol.domain.RestoreDeclaration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * Answers a service with the signed state. Without a usable state key there is no answer, so the
 * service is left without a lease; nothing about the recovery changes because of that.
 */
public class LeaseService {

    private final RecoveryContext context;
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
            ControlHeads heads,
            ControlLog log,
            Watermarks watermarks,
            GateAcknowledgements acknowledgements,
            StateSigner signer,
            ControlClock clock,
            FenceTiming timing,
            UnitOfWork transaction) {
        this.context = context;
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
        byte[] statement = transaction.call(() -> state(report)).bytes();
        return new SignedLease(Base64.getEncoder().encodeToString(statement), signer.sign(statement));
    }

    private LeaseStatement state(GateReport report) {
        ControlHead head = context.lockedHead();
        Instant now = clock.now();
        long floor = watermarks.observe(report.service(), report.watermark(), report.gateEpoch(), now);
        if (LeaseDecision.acknowledgement(head, report).isPresent()) {
            acknowledgements.keep(head.incident().orElseThrow(Problem::notFound), report, now);
        }
        boolean intake = head.intake() || openIntakeWhenOwnersAreOpen(head);
        return new LeaseStatement(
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
                RestoreDeclaration.ABSENT,
                floor);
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
