package com.ebenyra.apigateway.application;

import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;

/** Admits a request to a listed route within the caller's limits and passes it on. It decides no business matter. */
public final class GatewayService {

    private final Upstreams upstreams;
    private final Clock clock;
    private final int perSecond;
    private final int inFlight;
    private final Map<String, Semaphore> pools = new HashMap<>();
    private final Map<String, Window> windows = new HashMap<>();

    private record Window(long second, int used) {}

    /** @param perSecond requests of one caller in one second; {@code inFlight} requests at once to one service */
    public GatewayService(Upstreams upstreams, Clock clock, int perSecond, int inFlight) {
        if (perSecond < 1 || inFlight < 1) {
            throw new IllegalArgumentException("The gateway limits are positive");
        }
        this.upstreams = upstreams;
        this.clock = clock;
        this.perSecond = perSecond;
        this.inFlight = inFlight;
    }

    /** Which route a request is for. An unknown one and one of another audience are told apart only by permission. */
    public Routes.Match route(Actor actor, String method, String path) {
        Routes.Match match = Routes.find(method, path).orElseThrow(Problem::notFound);
        if (!actor.has(match.route().permission())) {
            throw Problem.forbidden();
        }
        return match;
    }

    public Reply forward(Actor actor, Routes.Match match, String query, String token, byte[] body) {
        if (!admit(actor.name())) {
            throw new Problem(ErrorKind.UNAVAILABLE, "RATE_LIMITED", "Too many requests; try again shortly", true);
        }
        Semaphore pool = pool(match.route().upstream());
        if (!pool.tryAcquire()) {
            throw new Problem(ErrorKind.UNAVAILABLE, "BUSY", "The service has no capacity; try again shortly", true);
        }
        try {
            return upstreams.send(new Upstreams.Forward(
                    match.route().upstream(), match.route().method(), match.target(), query, token, body));
        } finally {
            pool.release();
        }
    }

    private synchronized boolean admit(String caller) {
        long second = clock.instant().getEpochSecond();
        Window window = windows.get(caller);
        int used = window == null || window.second() != second ? 0 : window.used();
        if (used >= perSecond) {
            return false;
        }
        windows.put(caller, new Window(second, used + 1));
        return true;
    }

    private synchronized Semaphore pool(String upstream) {
        return pools.computeIfAbsent(upstream, name -> new Semaphore(inFlight));
    }
}
