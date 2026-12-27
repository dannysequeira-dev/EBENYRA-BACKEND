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

    /** A place for one request, held from before its body is read until its answer is written. */
    public static final class Permit implements AutoCloseable {

        private final List<Semaphore> held;

        private Permit(List<Semaphore> held) {
            this.held = held;
        }

        @Override
        public void close() {
            held.forEach(Semaphore::release);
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
        return new Permit(held);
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
