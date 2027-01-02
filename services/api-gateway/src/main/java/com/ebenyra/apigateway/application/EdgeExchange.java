package com.ebenyra.apigateway.application;

import com.ebenyra.apigateway.application.port.Authority;
import com.ebenyra.common.domain.identity.Digests;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The exchange of a session for a context, with the only cache of the gateway: contexts of reads for 5 s, an unknown
 * handle for 1 s, and hosts for 5 s. A change is always asked. Age counts from the sending of the question, and a
 * sign-out through this instance removes what it held and keeps answers under way out.
 */
public final class EdgeExchange {

    static final Duration READ_LIFE = Duration.ofSeconds(5);
    static final Duration UNKNOWN_LIFE = Duration.ofSeconds(1);
    private static final int SIZE = 4096;

    private record Held<T>(T value, long until) {}

    private final Authority authority;
    private final LongSupplier nanos;
    private final Map<String, Held<Authority.Answer>> answers = bounded();
    private final Map<String, Held<Authority.Host>> hosts = bounded();
    private final Map<String, Held<Boolean>> ended = bounded();

    public EdgeExchange(Authority authority, LongSupplier nanos) {
        this.authority = authority;
        this.nanos = nanos;
    }

    private static <T> Map<String, Held<T>> bounded() {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Held<T>> eldest) {
                return size() > SIZE;
            }
        };
    }

    private static String digest(String handle) {
        return handle == null ? "-" : Digests.sha256Hex(handle);
    }

    public Authority.Answer context(Authority.Question question) {
        if (question.write()) {
            return authority.evaluate(question);
        }
        String session = digest(question.handle());
        String key = session + "|" + question.host() + "|" + question.target() + "|" + question.required() + "|"
                + question.optional() + "|" + question.scope();
        long sent = nanos.getAsLong();
        synchronized (this) {
            // Only a handle has an answer of its own: without one, hosts and books must not share a refusal.
            var cached = question.handle() == null ? null : fresh(answers, session, sent);
            if (cached == null) {
                cached = fresh(answers, key, sent);
            }
            if (cached != null) {
                return cached;
            }
        }
        Authority.Answer answer = authority.evaluate(question);
        synchronized (this) {
            if (fresh(ended, session, nanos.getAsLong()) == null) {
                if (answer.refusal() == null) {
                    answers.put(key, new Held<>(answer, sent + READ_LIFE.toNanos()));
                } else if (answer.unknownSession() && question.handle() != null) {
                    answers.put(session, new Held<>(answer, sent + UNKNOWN_LIFE.toNanos()));
                }
            }
        }
        return answer;
    }

    public Authority.Host host(String name) {
        long sent = nanos.getAsLong();
        synchronized (this) {
            var cached = fresh(hosts, name, sent);
            if (cached != null) {
                return cached;
            }
        }
        Authority.Host host = authority.resolve(name);
        if (host.refusal() == null) {
            synchronized (this) {
                hosts.put(name, new Held<>(host, sent + READ_LIFE.toNanos()));
            }
        }
        return host;
    }

    /** Called before a sign-out is sent: nothing that this session held is used again. */
    public synchronized void forget(String handle) {
        if (handle == null) {
            return;
        }
        String session = digest(handle);
        answers.keySet().removeIf(key -> key.startsWith(session));
        // Longer than any answer under way may take to arrive.
        ended.put(
                session,
                new Held<>(true, nanos.getAsLong() + Duration.ofSeconds(30).toNanos()));
    }

    /** Whether a call through this instance ended or replaced this session a moment ago. */
    public synchronized boolean changed(String handle) {
        return handle != null && fresh(ended, digest(handle), nanos.getAsLong()) != null;
    }

    private static <T> T fresh(Map<String, Held<T>> map, String key, long now) {
        Held<T> held = map.get(key);
        if (held != null && now - held.until() >= 0) {
            map.remove(key);
            return null;
        }
        return held == null ? null : held.value();
    }
}
