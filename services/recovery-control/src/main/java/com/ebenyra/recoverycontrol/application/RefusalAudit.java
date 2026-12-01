package com.ebenyra.recoverycontrol.application;

import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records every refused authorization submission in the control log. The refused work has rolled
 * back, so the record commits in a transaction of its own. It holds a digest of what was submitted
 * and the refusal code, never the submitted bytes.
 */
public class RefusalAudit {

    private static final Logger LOG = LoggerFactory.getLogger(RefusalAudit.class);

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
            transaction.run(() -> log.enter(
                    kind,
                    LogEntries.of(
                            "refusal",
                            LogEntries.field("target", target),
                            LogEntries.field("submission", submissionDigest),
                            LogEntries.field("code", refused.code())),
                    actor));
            throw refused;
        }
    }
}
