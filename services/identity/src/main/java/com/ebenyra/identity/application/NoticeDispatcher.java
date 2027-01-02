package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import java.time.Clock;
import java.time.Duration;

/** Sends the notices of the outbox after their change was committed; a notice that was not taken is tried again. */
public class NoticeDispatcher {

    private static final int PER_TENANT = 10;
    private static final int BATCH = 50;
    private static final Duration BUDGET = Duration.ofSeconds(10);

    private final UnitOfWork transaction;
    private final Notices notices;
    private final Mailer mailer;
    private final Clock clock;

    public NoticeDispatcher(UnitOfWork transaction, Notices notices, Mailer mailer, Clock clock) {
        this.transaction = transaction;
        this.notices = notices;
        this.mailer = mailer;
        this.clock = clock;
    }

    public void dispatch() {
        var due = transaction.call(() -> notices.claim(clock.instant(), PER_TENANT, BATCH));
        long deadline = System.nanoTime() + BUDGET.toNanos();
        for (Notices.Due notice : due) {
            // What is left was claimed with a later next attempt and is sent then.
            if (System.nanoTime() - deadline >= 0) {
                return;
            }
            if (mailer.deliver(new Mailer.Message(notice.recipient(), notice.kind(), notice.host(), null))) {
                transaction.run(() -> notices.sent(notice.id(), clock.instant()));
            }
        }
    }

    public Duration oldestPending() {
        return transaction.readOnly(() -> notices.oldestPending(clock.instant()));
    }
}
