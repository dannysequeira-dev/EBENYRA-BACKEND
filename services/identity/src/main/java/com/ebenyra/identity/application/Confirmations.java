package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Authentication again by mail, for a person without a second factor and without a proof of a recent authentication: a
 * provider sign-in may have happened long ago. The link works for the session that asked for it only.
 */
public class Confirmations {

    private static final Duration LIFE = Duration.ofMinutes(10);
    private static final String KIND = "RECOVERY";

    private final SessionService sessionService;
    private final SecondFactor secondFactor;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Secrets secrets;
    private final Mailer mailer;
    private final Records records;
    private final Clock clock;

    public Confirmations(
            SessionService sessionService,
            SecondFactor secondFactor,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            Mailer mailer,
            Records records,
            Clock clock) {
        this.sessionService = sessionService;
        this.secondFactor = secondFactor;
        this.subjects = subjects;
        this.sessions = sessions;
        this.attempts = attempts;
        this.keys = keys;
        this.secrets = secrets;
        this.mailer = mailer;
        this.records = records;
        this.clock = clock;
    }

    private record Asked(Mailer.Message message, Problem refusal) {}

    public void request(Call call, String handle, String host) {
        mailer.requireAvailable();
        String token = secrets.next();
        Asked asked = sessionService.act(handle, host, SessionService.Use.RESTRICTED_TOO, live -> {
            Subjects.Subject subject = live.subject();
            Instant now = clock.instant();
            if (secondFactor.enrolled(subject.id())) {
                return new Asked(null, Refusals.notAllowed());
            }
            String counter = keys.of("confirm|" + subject.id());
            attempts.lock(counter);
            if (attempts.requestsOfName(KIND, counter, now.minus(Throttle.WINDOW)) >= Throttle.MAILS_PER_NAME) {
                attempts.countRefusal("MAIL_NAME", now);
                return new Asked(null, Refusals.tryLater());
            }
            attempts.reserve(new Attempts.Reservation(UUID.randomUUID(), KIND, counter, counter, counter, null, now));
            subjects.createHostToken(
                    Digests.sha256Hex(token),
                    "CONFIRM",
                    subject,
                    live.epoch(),
                    now.plus(LIFE),
                    live.session().id().toString());
            return new Asked(new Mailer.Message(subject.email(), Mailer.Kind.CONFIRM, host, token), null);
        });
        if (asked.refusal() != null) {
            throw asked.refusal();
        }
        mailer.send(asked.message());
    }

    public SignIn.Changed complete(Call call, String handle, String host, String token) {
        String rotated = secrets.next();
        Optional<SignIn.Changed> changed = sessionService.act(handle, host, SessionService.Use.RESTRICTED_TOO, live -> {
            Subjects.Subject subject = live.subject();
            Instant now = clock.instant();
            boolean right = !secondFactor.enrolled(subject.id())
                    && subjects.consumeToken(Digests.sha256Hex(String.valueOf(token)), "CONFIRM", live.epoch(), now)
                            .filter(found -> found.subjectId().equals(subject.id()))
                            .filter(found -> Objects.equals(
                                    found.host(), live.session().id().toString()))
                            .isPresent();
            if (!right) {
                records.refused(
                        call, live.epoch(), subject.realmId(), subject.id(), "session.confirm", "TOKEN_INVALID");
                return Optional.empty();
            }
            sessions.rotateHandle(live.session().id(), Digests.sha256Hex(rotated));
            // Level and restriction stay: a restricted session may then enrol and nothing else.
            sessions.confirmedAgain(live.session().id(), now);
            records.done(call, live.epoch(), subject.realmId(), subject.id(), "session.confirm", "MAIL");
            return Optional.of(new SignIn.Changed(rotated));
        });
        return changed.orElseThrow(Refusals::token);
    }
}
