package com.ebenyra.apigateway.application;

import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

/** Admits a request to a listed route within the caller's limits and passes it on. It decides no business matter. */
public final class GatewayService {

    private final Upstreams upstreams;
    private final Clock clock;
    private final Limits limits;
    private final Semaphore all;
    private final Map<String, Semaphore> pools = new HashMap<>();
    private final Map<String, Window> windows = new HashMap<>();

    private record Window(long second, int used) {}

    /**
     * What one instance takes on at once. Every request in flight holds its body and its answer in memory, so these
     * bound the memory of the instance.
     *
     * @param perSecond requests of one caller in one second
     * @param inFlight requests at once, of everybody
     * @param perCaller requests at once of one caller
     * @param perUpstream requests at once to one service
     */
    public record Limits(int perSecond, int inFlight, int perCaller, int perUpstream) {
        public Limits {
            if (perSecond < 1 || inFlight < 1 || perCaller < 1 || perUpstream < 1) {
                throw new IllegalArgumentException("The gateway limits are positive");
            }
        }
    }

    /**
     * What one tenant and one book may take of the instance, below the total, so that one cannot starve another.
     */
    public record ScopeLimits(int perTenant, int perBook, int tenantPerSecond, int bookPerSecond) {
        public ScopeLimits {
            if (perTenant < 1 || perBook < 1 || tenantPerSecond < 1 || bookPerSecond < 1) {
                throw new IllegalArgumentException("The gateway limits are positive");
            }
        }
    }

    /** A place for one request, held from before its body is read until its answer is written. */
    public static final class Permit implements AutoCloseable {

        private final Runnable release;

        private Permit(Runnable release) {
            this.release = release;
        }

        @Override
        public void close() {
            release.run();
        }
    }

    public GatewayService(Upstreams upstreams, Clock clock, Limits limits) {
        this.upstreams = upstreams;
        this.clock = clock;
        this.limits = limits;
        this.all = new Semaphore(limits.inFlight());
    }

    /** Which route a request is for. An unknown one and one of another audience are told apart only by permission. */
    public Routes.Match route(Actor actor, String method, String path) {
        Routes.Match match = Routes.find(method, path).orElseThrow(Problem::notFound);
        if (!actor.has(match.route().permission())) {
            throw Problem.forbidden();
        }
        return match;
    }

    /** Takes a place for the request, or refuses it before anything of its body is taken in. */
    public Permit admit(Actor actor, Routes.Match match) {
        if (!withinRate(actor.name())) {
            throw new Problem(ErrorKind.UNAVAILABLE, "RATE_LIMITED", "Too many requests; try again shortly", true);
        }
        List<Semaphore> held = new ArrayList<>();
        for (Semaphore pool : List.of(
                pool("caller " + actor.name(), limits.perCaller()),
                pool("upstream " + match.route().upstream(), limits.perUpstream()),
                all)) {
            if (!pool.tryAcquire()) {
                held.forEach(Semaphore::release);
                throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No capacity; try again shortly", true);
            }
            held.add(pool);
        }
        return new Permit(() -> held.forEach(Semaphore::release));
    }

    /** Places held by name and removed when free, so that names of callers do not gather. */
    private final Map<String, Integer> held = new HashMap<>();

    private final Map<String, Integer> rates = new HashMap<>();
    private long rateSecond;

    /**
     * The first place of a request of a person, before S02 has answered: the source is what is counted, and the total
     * is the one that legacy callers share.
     */
    public Permit admitSource(String source) {
        return admitSource(source, true, false);
    }

    /**
     * Places below the total keep what is not proven yet from shutting people out. Players never take the quarter that
     * is kept for staff. Requests of whom S02 has not yet said anything, with or without a session cookie, share a
     * smaller number, and one source only a few of those. Unproven staff take half of the kept quarter at most, so that
     * invented cookies leave places for staff whose session S02 has accepted.
     *
     * @param source the address, or the network that it is counted as
     * @param unproven a route that needs no session, or a session that S02 has not accepted yet
     */
    public Permit admitSource(String source, boolean staff, boolean unproven) {
        int total = limits.inFlight();
        List<Place> places = new ArrayList<>();
        places.add(new Place("source " + source, limits.perCaller(), true));
        if (!staff) {
            places.add(new Place("players", Math.max(1, total - total / 4), false));
        }
        if (unproven) {
            // Players and staff do not share this pool: a crowd at the brands does not close the staff sign-in.
            places.add(new Place(
                    staff ? "unproven staff" : "unproven players",
                    Math.max(1, staff ? total / 8 : total * 3 / 8),
                    false));
            places.add(new Place("unproven " + source, Math.max(1, limits.perCaller() / 3), false));
        }
        return admitNamed(places, limits.perSecond(), true);
    }

    /** The places of a person, a tenant, a book and a service, once S02 has said who and where. */
    public Permit admitPerson(String principal, String tenant, String book, String upstream, ScopeLimits scopes) {
        List<Permit> taken = new ArrayList<>();
        try {
            if (principal != null) {
                taken.add(admitNamed(named("person " + principal, limits.perCaller()), limits.perSecond(), false));
            }
            if (tenant != null) {
                taken.add(admitNamed(named("tenant " + tenant, scopes.perTenant()), scopes.tenantPerSecond(), false));
            }
            if (book != null) {
                taken.add(admitNamed(named("book " + book, scopes.perBook()), scopes.bookPerSecond(), false));
            }
            if (!pool("upstream " + upstream, limits.perUpstream()).tryAcquire()) {
                throw busy();
            }
        } catch (Problem refused) {
            taken.forEach(Permit::close);
            throw refused;
        }
        Semaphore upstreamPool = pool("upstream " + upstream, limits.perUpstream());
        return new Permit(() -> {
            upstreamPool.release();
            taken.forEach(Permit::close);
        });
    }

    /** A counted name with its places; {@code rated} names are also counted by the second. */
    private record Place(String name, int atOnce, boolean rated) {}

    private static List<Place> named(String name, int atOnce) {
        return List.of(new Place(name, atOnce, true));
    }

    private synchronized Permit admitNamed(List<Place> places, int perSecond, boolean total) {
        long second = clock.instant().getEpochSecond();
        if (second != rateSecond) {
            rates.clear();
            rateSecond = second;
        }
        for (Place place : places) {
            if (place.rated() && rates.getOrDefault(place.name(), 0) >= perSecond) {
                throw new Problem(ErrorKind.UNAVAILABLE, "RATE_LIMITED", "Too many requests; try again shortly", true);
            }
        }
        for (Place place : places) {
            if (held.getOrDefault(place.name(), 0) >= place.atOnce()) {
                throw busy();
            }
        }
        if (total && !all.tryAcquire()) {
            throw busy();
        }
        places.forEach(place -> {
            if (place.rated()) {
                rates.merge(place.name(), 1, Integer::sum);
            }
            held.merge(place.name(), 1, Integer::sum);
        });
        return new Permit(() -> {
            synchronized (this) {
                places.forEach(
                        place -> held.computeIfPresent(place.name(), (key, used) -> used == 1 ? null : used - 1));
            }
            if (total) {
                all.release();
            }
        });
    }

    private static Problem busy() {
        return new Problem(ErrorKind.UNAVAILABLE, "BUSY", "No capacity; try again shortly", true);
    }

    public Reply forward(Routes.Match match, String query, String token, byte[] body) {
        return upstreams.send(new Upstreams.Forward(
                match.route().upstream(), match.route().method(), match.target(), query, token, body));
    }

    private synchronized boolean withinRate(String caller) {
        long second = clock.instant().getEpochSecond();
        Window window = windows.get(caller);
        int used = window == null || window.second() != second ? 0 : window.used();
        if (used >= limits.perSecond()) {
            return false;
        }
        windows.put(caller, new Window(second, used + 1));
        return true;
    }

    private synchronized Semaphore pool(String name, int size) {
        return pools.computeIfAbsent(name, unused -> new Semaphore(size));
    }
}
