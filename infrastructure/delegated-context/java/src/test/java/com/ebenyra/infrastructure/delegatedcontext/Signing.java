package com.ebenyra.infrastructure.delegatedcontext;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Synthetic keys, a movable monotonic clock and an S02 that answers from memory. */
final class Signing {

    static final Instant S02_TIME = Instant.parse("2027-01-01T12:00:00Z");
    static final UUID TENANT = UUID.fromString("00000000-0000-4000-8000-00000000000a");
    static final UUID BOOK = UUID.fromString("00000000-0000-4000-8000-00000000000b");

    final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    final ECKey key = key("k1");
    final List<Map<String, Object>> published =
            new ArrayList<>(List.of(key.toPublicJWK().toJSONObject()));
    long epoch = 3;
    boolean down;
    long roundTrip;
    int fetches;

    static ECKey key(String id) {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(id).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    KeySet keys(long floor, RemoteClock clock) {
        KeySet keys = new KeySet(
                () -> {
                    fetches++;
                    if (down) {
                        throw new IllegalStateException("down");
                    }
                    nanos.addAndGet(roundTrip);
                    return new KeySource.Answer(epoch, S02_TIME, published);
                },
                clock,
                nanos::get,
                floor);
        keys.refresh();
        return keys;
    }

    ContextVerifier verifier() {
        return new ContextVerifier(keys(1, new RemoteClock(nanos::get)), "trading-operations");
    }

    void advance(Duration duration) {
        nanos.addAndGet(duration.toNanos());
    }

    static DelegatedContext context(RequestBinding binding) {
        long now = S02_TIME.getEpochSecond();
        return new DelegatedContext(
                "trading-operations",
                "api-gateway",
                DelegatedContext.PrincipalKind.STAFF,
                UUID.randomUUID().toString(),
                UUID.randomUUID(),
                binding == null ? DelegatedContext.AccessClass.READ : DelegatedContext.AccessClass.MUTATE,
                Set.of("trading:read"),
                new ContextScope.Book(TENANT, BOOK, null),
                null,
                "L2",
                now - 60,
                UUID.randomUUID(),
                4,
                3,
                now,
                now + (binding == null ? 30 : 10),
                UUID.randomUUID(),
                binding);
    }

    String sign(Map<String, Object> claims) {
        return sign(header().build(), claims, key);
    }

    static JWSHeader.Builder header() {
        return new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType(DelegatedContext.TYPE))
                .keyID("k1");
    }

    static String sign(JWSHeader header, Map<String, Object> claims, ECKey key) {
        JWSObject object = new JWSObject(header, new Payload(claims));
        try {
            object.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return object.serialize();
    }
}
