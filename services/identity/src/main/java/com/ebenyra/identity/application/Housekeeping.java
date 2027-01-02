package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Removes what is used, expired or ended. Facts and audit are never removed. */
public class Housekeeping {

    private static final Duration ATTEMPTS_KEPT = Duration.ofHours(48);
    private static final Duration ENDED_KEPT = Duration.ofHours(24);

    private final UnitOfWork transaction;
    private final Attempts attempts;
    private final Sessions sessions;
    private final Subjects subjects;
    private final Clock clock;
    private final PasskeyStore passkeys;
    private final Invitations invitations;

    public Housekeeping(
            UnitOfWork transaction,
            Attempts attempts,
            Sessions sessions,
            Subjects subjects,
            PasskeyStore passkeys,
            Invitations invitations,
            Clock clock) {
        this.transaction = transaction;
        this.attempts = attempts;
        this.sessions = sessions;
        this.subjects = subjects;
        this.clock = clock;
        this.passkeys = passkeys;
        this.invitations = invitations;
    }

    public void purge() {
        transaction.run(() -> {
            Instant now = clock.instant();
            attempts.purge(now.minus(ATTEMPTS_KEPT));
            sessions.purge(now, now.minus(ENDED_KEPT));
            subjects.purge(now);
            passkeys.purge(now);
            invitations.purge(now);
        });
    }
}
