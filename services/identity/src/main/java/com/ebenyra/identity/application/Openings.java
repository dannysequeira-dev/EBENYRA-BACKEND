package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** What follows a proven first or second factor: a challenge for the next one, or a session. Within the open transaction. */
public class Openings {

    static final int SESSION_LIMIT = 10;
    static final int DEVICE_KEPT = 5;
    private static final Duration DEVICE_LIFE = Duration.ofDays(90);
    private static final Duration CHALLENGE_LIFE = Duration.ofMinutes(5);

    private final Subjects subjects;
    private final Sessions sessions;
    private final Factors factors;
    private final PasskeyStore passkeys;
    private final Secrets secrets;
    private final SessionService sessionService;
    private final Records records;
    private final Clock clock;

    public Openings(
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Secrets secrets,
            SessionService sessionService,
            Records records,
            Clock clock) {
        this.subjects = subjects;
        this.sessions = sessions;
        this.factors = factors;
        this.passkeys = passkeys;
        this.secrets = secrets;
        this.sessionService = sessionService;
        this.records = records;
        this.clock = clock;
    }

    /**
     * @param status SIGNED_IN, ENROLMENT_REQUIRED (the session opens the enrolment only), FACTOR_REQUIRED,
     *     TERMS_REQUIRED or LINKED
     * @param challenge the token of the next step
     */
    public record SignedIn(
            String status, String handle, String deviceToken, SessionService.View session, String challenge) {}

    /**
     * What the browser brought with it.
     *
     * @param provenAt when the person authenticated, if not now: a provider sign-in is only as recent as it can prove
     */
    record Browser(String previousHandle, String deviceToken, boolean known, Instant provenAt) {
        Browser(String previousHandle, String deviceToken, boolean known) {
            this(previousHandle, deviceToken, known, null);
        }
    }

    /** Empty for staff without a second factor: nothing is opened for them. */
    Optional<SignedIn> afterFirstFactor(
            Call call, Place place, Subjects.Subject subject, long epoch, Browser browser, String method) {
        if (factors.confirmed(subject.id()).isPresent()
                || !passkeys.of(subject.id()).isEmpty()) {
            String token = secrets.next();
            subjects.createHostToken(
                    Digests.sha256Hex(token),
                    "FACTOR",
                    subject,
                    epoch,
                    clock.instant().plus(CHALLENGE_LIFE),
                    place.host());
            return Optional.of(new SignedIn("FACTOR_REQUIRED", null, null, null, token));
        }
        if (place.audience() == Audience.STAFF) {
            return Optional.empty();
        }
        boolean restricted = place.access().secondFactorRequired();
        return Optional.of(open(call, place, subject, Assurance.L1, restricted, epoch, browser, method));
    }

    SignedIn open(
            Call call,
            Place place,
            Subjects.Subject subject,
            Assurance assurance,
            boolean restricted,
            long epoch,
            Browser browser,
            String method) {
        Instant now = clock.instant();
        if (browser.previousHandle() != null) {
            sessions.find(Digests.sha256Hex(browser.previousHandle()))
                    .filter(session -> !session.ended())
                    .ifPresent(session -> sessions.end(session.id(), "REPLACED", now));
        }
        List<Sessions.Session> live = sessions.live(subject.id());
        for (int i = 0; i <= live.size() - SESSION_LIMIT; i++) {
            sessions.end(live.get(i).id(), "SESSION_LIMIT", now);
        }
        String handle = secrets.next();
        Instant provenAt = browser.provenAt() == null ? now : browser.provenAt();
        Sessions.Session session = sessionService.open(place, subject, assurance, restricted, epoch, handle, provenAt);
        String device = browser.deviceToken();
        // A browser is remembered only after everything that this subject needs has been proven.
        if (!restricted && !browser.known()) {
            device = secrets.next();
            sessions.rememberDevice(
                    Digests.sha256Hex(device),
                    subject.id(),
                    subject.realmId(),
                    place.host(),
                    now,
                    now.plus(DEVICE_LIFE),
                    DEVICE_KEPT);
        }
        records.done(call, epoch, subject.realmId(), subject.id(), "session.open", method);
        Instant idleEnd = now.plusSeconds(session.idleSeconds());
        return new SignedIn(
                restricted ? "ENROLMENT_REQUIRED" : "SIGNED_IN",
                handle,
                restricted ? null : device,
                new SessionService.View(
                        session.id(),
                        subject.id(),
                        place.audience().name(),
                        assurance.name(),
                        provenAt,
                        idleEnd.isBefore(session.expiresAt()) ? idleEnd : session.expiresAt(),
                        session.expiresAt()),
                null);
    }
}
