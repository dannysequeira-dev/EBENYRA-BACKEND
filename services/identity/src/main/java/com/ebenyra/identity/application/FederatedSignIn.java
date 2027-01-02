package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.IdentityProvider;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.identity.domain.SourceAddress;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Sign-in and linking at the OpenID provider, for players. An equal address never links anything. */
public class FederatedSignIn {

    private static final String METHOD = "google";
    private static final String KIND = "FEDERATED";
    private static final Duration FLOW_LIFE = Duration.ofMinutes(10);
    private static final Duration PENDING_LIFE = Duration.ofHours(72);

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Directory directory;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Federation federation;
    private final IdentityProvider provider;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Secrets secrets;
    private final SecondFactor secondFactor;
    private final Openings openings;
    private final SessionService sessionService;
    private final Notices notices;
    private final Records records;
    private final Limits limits;
    private final Clock clock;
    private final Redemptions redemptions;
    private final Settings settings;

    public FederatedSignIn(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Federation federation,
            IdentityProvider provider,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            SecondFactor secondFactor,
            Openings openings,
            SessionService sessionService,
            Notices notices,
            Records records,
            Limits limits,
            Clock clock,
            Settings settings,
            Redemptions redemptions) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.directory = directory;
        this.subjects = subjects;
        this.sessions = sessions;
        this.federation = federation;
        this.provider = provider;
        this.attempts = attempts;
        this.keys = keys;
        this.secrets = secrets;
        this.secondFactor = secondFactor;
        this.openings = openings;
        this.sessionService = sessionService;
        this.notices = notices;
        this.records = records;
        this.limits = limits;
        this.clock = clock;
        this.settings = settings;
        this.redemptions = redemptions;
    }

    /**
     * @param redirectTemplate the exact callback, with {host} for the verified host of the brand
     * @param termsVersion stored with an acceptance
     */
    public record Settings(String redirectTemplate, String termsVersion) {}

    /** @param browserToken goes into the short cookie that the callback has to come with */
    public record Started(String authorizationUrl, String browserToken) {}

    private record Outcome(Openings.SignedIn value, Problem refusal) {}

    private record Consumed(Federation.Flow flow, Problem refusal) {}

    /** @param handle the session that wants to link; null to sign in */
    public Started start(Call call, String host, String purpose, String handle) {
        epochs.requireOpen();
        String network = call.network();
        Place place = brand(host);
        boolean link = "LINK".equals(purpose);
        if (!link && !"LOGIN".equals(purpose)) {
            throw Problem.invalid("PURPOSE_UNKNOWN", "Unknown purpose");
        }
        String state = secrets.next();
        String browser = secrets.next();
        IdentityProvider.Request request = request(place, state, secrets.next(), secrets.next());
        String url = provider.authorizationUrl(place.access().tenantId(), request);
        boolean started = transaction.call(() -> {
            long epoch = epochs.admit();
            Instant now = clock.instant();
            Subjects.Realm realm = place.realm(subjects);
            String session = null;
            if (link) {
                SessionService.Live live = sessionService
                        .authenticate(handle, place.host(), Optional.of(place.access()))
                        .orElseThrow(Refusals::session);
                sessionService.requireRecent(
                        live, secondFactor.level(live.subject().id()));
                session = Digests.sha256Hex(handle);
            }
            String source = keys.of("source|" + network);
            String realmKey = keys.of("realm|" + realm.id());
            Instant since = now.minus(Throttle.WINDOW);
            attempts.lock(source);
            String aggregate = keys.of("aggregate|" + SourceAddress.coarse(call.source()));
            int ofSource = attempts.requestsOfSource(KIND, source, since);
            if (ofSource >= Throttle.STARTS_PER_SOURCE
                    || (attempts.requestsOfRealm(KIND, realmKey, since) >= limits.realmRequests()
                            && (ofSource >= Throttle.PRESSURE_SOURCE_FREE
                                    || attempts.requestsOfNet(KIND, aggregate, since)
                                            >= Throttle.PRESSURE_AGGREGATE_FREE))) {
                attempts.countRefusal("FEDERATED_LIMIT", now);
                return false;
            }
            attempts.reserve(
                    new Attempts.Reservation(UUID.randomUUID(), KIND, realmKey, source, source, aggregate, null, now));
            federation.start(
                    Digests.sha256Hex(state),
                    new Federation.Flow(
                            Digests.sha256Hex(browser),
                            request.nonce(),
                            request.verifier(),
                            place.host(),
                            purpose,
                            session,
                            now.plus(FLOW_LIFE),
                            epoch));
            return true;
        });
        if (!started) {
            throw Refusals.tryLater();
        }
        return new Started(url, browser);
    }

    /** The callback. The state is consumed first, so that a repeated or parallel one creates nothing. */
    public Openings.SignedIn complete(
            Call call,
            String host,
            String state,
            String code,
            String browserToken,
            String deviceToken,
            String previousHandle) {
        epochs.requireOpen();
        call.network();
        Place place = brand(host);
        Consumed consumed = transaction.call(() -> {
            long epoch = epochs.admit();
            if (redemptions.exhausted(call)) {
                return new Consumed(null, Refusals.tryLater());
            }
            Optional<Federation.Flow> flow = federation
                    .consume(Digests.sha256Hex(String.valueOf(state)), epoch, clock.instant())
                    .filter(found -> found.browserDigest().equals(Digests.sha256Hex(String.valueOf(browserToken))))
                    .filter(found -> found.host().equals(place.host()));
            if (flow.isEmpty()) {
                redemptions.failed(call, "STATE_INVALID");
                return new Consumed(null, Refusals.again());
            }
            return new Consumed(flow.get(), null);
        });
        if (consumed.refusal() != null) {
            throw consumed.refusal();
        }
        Federation.Flow flow = consumed.flow();
        IdentityProvider.Claims claims = provider.redeem(
                place.access().tenantId(), request(place, state, flow.nonce(), flow.verifier()), String.valueOf(code));
        Outcome outcome = transaction.call(() -> {
            long epoch = epochs.admit();
            Subjects.Realm realm = place.realm(subjects);
            attempts.lock(keys.of("external|" + realm.id() + "|" + claims.issuer() + "|" + claims.subject()));
            Optional<UUID> linked = federation.subjectOf(realm.id(), claims.issuer(), claims.subject());
            return "LINK".equals(flow.purpose())
                    ? link(call, place, realm, epoch, flow, claims, linked)
                    : login(call, place, realm, epoch, claims, linked, deviceToken, previousHandle);
        });
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
        return outcome.value();
    }

    /** The person who is new through the provider accepts the terms; only then does the subject become active. */
    public Openings.SignedIn acceptTerms(Call call, String host, String token, boolean acceptTerms) {
        epochs.requireOpen();
        call.network();
        Place place = brand(host);
        if (!acceptTerms) {
            throw Problem.invalid("TERMS_NOT_ACCEPTED", "The terms must be accepted");
        }
        if (!place.access().registration(METHOD)) {
            throw Refusals.notAllowed();
        }
        Outcome outcome = transaction.call(() -> {
            long epoch = epochs.admit();
            if (redemptions.exhausted(call)) {
                return new Outcome(null, Refusals.tryLater());
            }
            Optional<Subjects.Subject> found = subjects.consumeToken(
                            Digests.sha256Hex(String.valueOf(token)), "TERMS", epoch, clock.instant())
                    .filter(value -> Objects.equals(value.host(), place.host()))
                    .flatMap(value -> subjects.lock(value.subjectId()))
                    .filter(subject -> subject.state() == SubjectState.PENDING);
            if (found.isEmpty()) {
                redemptions.failed(call, "TOKEN_INVALID");
                return new Outcome(null, Refusals.token());
            }
            Subjects.Subject subject = found.get();
            federation.accepted(subject.id(), settings.termsVersion());
            long version = subjects.change(subject.id(), SubjectState.ACTIVE);
            records.fact(call, epoch, "IdentityCreated", subject.id(), version, Map.of("audience", "PLAYER"));
            records.done(call, epoch, subject.realmId(), subject.id(), "registration.terms", "GOOGLE");
            return new Outcome(
                    openings.afterFirstFactor(
                                    call,
                                    place,
                                    subjects.lock(subject.id()).orElseThrow(),
                                    epoch,
                                    new Openings.Browser(null, null, false, provenAt(null)),
                                    "GOOGLE")
                            .orElseThrow(),
                    null);
        });
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
        return outcome.value();
    }

    private Outcome link(
            Call call,
            Place place,
            Subjects.Realm realm,
            long epoch,
            Federation.Flow flow,
            IdentityProvider.Claims claims,
            Optional<UUID> linked) {
        // The callback carries no session: the one that asked must still live.
        Optional<SessionService.Live> found =
                sessionService.authenticateDigest(flow.sessionDigest(), place.host(), Optional.of(place.access()));
        if (found.isEmpty()) {
            return new Outcome(null, Refusals.session());
        }
        SessionService.Live live = found.get();
        Subjects.Subject subject = live.subject();
        sessionService.requireRecent(live, secondFactor.level(subject.id()));
        if (linked.isPresent() && !linked.get().equals(subject.id())) {
            records.refused(call, epoch, realm.id(), subject.id(), "identity.link", "IDENTITY_IN_USE");
            return new Outcome(
                    null, Problem.conflict("IDENTITY_IN_USE", "This account at the provider is already in use"));
        }
        if (linked.isEmpty()) {
            Instant now = clock.instant();
            federation.link(
                    new Federation.Identity(UUID.randomUUID(), subject.id(), claims.issuer(), now),
                    realm.id(),
                    claims.subject());
            sessions.forgetDevices(subject.id());
            subjects.voidTokens(subject.id());
            subjects.newCredentialVersion(subject.id());
            sessions.endAll(subject.id(), live.session().id(), "CREDENTIAL_CHANGED", now);
            long version = subjects.change(subject.id(), subject.state());
            records.fact(call, epoch, "ExternalIdentityLinked", subject.id(), version, Map.of("method", "external"));
            records.done(call, epoch, realm.id(), subject.id(), "identity.link", "GOOGLE");
            notices.queue(subject.id(), Mailer.Kind.METHOD_CHANGED, place.host(), 1, now);
        }
        return new Outcome(new Openings.SignedIn("LINKED", null, null, null, null), null);
    }

    private Outcome login(
            Call call,
            Place place,
            Subjects.Realm realm,
            long epoch,
            IdentityProvider.Claims claims,
            Optional<UUID> linked,
            String deviceToken,
            String previousHandle) {
        Instant now = clock.instant();
        if (linked.isPresent()) {
            Subjects.Subject subject = subjects.lock(linked.get()).orElse(null);
            if (subject != null && subject.state() == SubjectState.PENDING) {
                return terms(place, subject, epoch);
            }
            if (subject == null || subject.state() != SubjectState.ACTIVE) {
                records.anonymous(call, epoch, realm.id(), linked.get(), "session.open", false, "STATE");
                return new Outcome(null, Refusals.signIn());
            }
            boolean known = deviceToken != null
                    && sessions.knownDevice(Digests.sha256Hex(deviceToken), subject.id(), place.host(), now);
            return new Outcome(
                    openings.afterFirstFactor(
                                    call,
                                    place,
                                    subject,
                                    epoch,
                                    new Openings.Browser(
                                            previousHandle, deviceToken, known, provenAt(claims.authenticatedAt())),
                                    "GOOGLE")
                            .orElseThrow(),
                    null);
        }
        String hint = hint(claims);
        if (claims.emailVerified() && subjects.verified(realm.id(), hint).isPresent()) {
            redemptions.failed(call, "LINK_REQUIRED");
            return new Outcome(
                    null, Problem.conflict("LINK_REQUIRED", "Sign in as before and link the account in the settings"));
        }
        if (!place.access().registration(METHOD)) {
            return new Outcome(null, Refusals.notAllowed());
        }
        UUID id = UUID.randomUUID();
        subjects.createFederatedPending(id, realm.id(), hint, now, now.plus(PENDING_LIFE));
        federation.link(
                new Federation.Identity(UUID.randomUUID(), id, claims.issuer(), now), realm.id(), claims.subject());
        return terms(place, subjects.lock(id).orElseThrow(), epoch);
    }

    private Outcome terms(Place place, Subjects.Subject subject, long epoch) {
        String token = secrets.next();
        subjects.createHostToken(
                Digests.sha256Hex(token),
                "TERMS",
                subject,
                epoch,
                clock.instant().plus(FLOW_LIFE),
                place.host());
        return new Outcome(new Openings.SignedIn("TERMS_REQUIRED", null, null, null, token), null);
    }

    /**
     * A verified auth_time of the last minutes, or a time that no sensitive action accepts: the provider may have
     * signed the person in long ago. A second factor of EBENYRA is an authentication of its own.
     */
    private Instant provenAt(Instant stated) {
        Instant now = clock.instant();
        boolean recent = stated != null
                && stated.isAfter(now.minus(Duration.ofMinutes(5)))
                && !stated.isAfter(now.plus(Duration.ofMinutes(1)));
        return recent ? stated : now.minus(Duration.ofDays(1));
    }

    /** What the provider states, as a hint; a stated text that is no address is kept as none. */
    private static String hint(IdentityProvider.Claims claims) {
        try {
            return LoginName.of(claims.email()).value();
        } catch (Problem unusable) {
            return "unknown@provider.invalid";
        }
    }

    /** Staff have no realm policy that allows the provider, so only a brand host does. */
    private Place brand(String host) {
        Place place = Place.of(directory, host);
        if (place.access() == null || !place.access().signInWith(METHOD)) {
            throw Refusals.notAllowed();
        }
        return place;
    }

    private IdentityProvider.Request request(Place place, String state, String nonce, String verifier) {
        return new IdentityProvider.Request(
                settings.redirectTemplate().replace("{host}", place.host()), state, nonce, verifier);
    }
}
