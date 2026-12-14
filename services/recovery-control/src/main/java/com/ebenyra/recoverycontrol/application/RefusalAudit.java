package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records every refused or failed authorization submission in the control log. The record commits in
 * a transaction of its own. It holds a digest of what was submitted and the refusal code, or a
 * generic code for an unexpected failure, never the submitted bytes. If the log itself cannot be
 * written, nothing can be recorded.
 */
public class RefusalAudit {

    private static final Logger LOG = LoggerFactory.getLogger(RefusalAudit.class);

    private static final String UNEXPECTED = "UNEXPECTED_FAILURE";

    private final ControlLog log;
    private final UnitOfWork transaction;

    public RefusalAudit(ControlLog log, UnitOfWork transaction) {
        this.log = log;
        this.transaction = transaction;
    }

    /**
     * @param kind the log entry kind of a refusal
     * @param target the incident or {@code -}
     * @param submissionDigest of what was submitted, or {@code -}
     */
    <T> T audited(String kind, String target, String submissionDigest, String actor, Supplier<T> work) {
        try {
            return work.get();
        } catch (Problem refused) {
            LOG.warn("{} by {} for {}: {}", kind, actor, target, refused.code());
            record(kind, target, submissionDigest, actor, refused.code());
            throw refused;
        } catch (RuntimeException failed) {
            // Only the generic code is kept. It does not say whether the work was committed.
            LOG.error("{} by {} for {}: {}", kind, actor, target, UNEXPECTED, failed);
            try {
                record(kind, target, submissionDigest, actor, UNEXPECTED);
            } catch (RuntimeException unrecorded) {
                failed.addSuppressed(unrecorded);
            }
            throw failed;
        }
    }

    private void record(String kind, String target, String submissionDigest, String actor, String code) {
        transaction.run(() -> log.enter(
                kind,
                LogEntries.of(
                        "refusal",
                        LogEntries.field("target", target),
                        LogEntries.field("submission", submissionDigest),
                        LogEntries.field("code", code)),
                actor));
    }
}
