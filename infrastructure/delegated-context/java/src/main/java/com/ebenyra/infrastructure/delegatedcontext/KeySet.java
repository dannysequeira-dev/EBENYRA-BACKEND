package com.ebenyra.infrastructure.delegatedcontext;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import java.security.interfaces.ECPublicKey;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The public keys and the epoch of S02 as last answered. Each answer replaces the whole set, so a removed key stops
 * counting. Without an answer the set is kept for 10 minutes; below the configured epoch floor nothing is accepted. An
 * unknown key causes one more read, at most every 5 s.
 */
public final class KeySet {

    private static final Logger LOG = LoggerFactory.getLogger(KeySet.class);
    private static final long KEEP = Duration.ofMinutes(10).toNanos();
    private static final long EXTRA_READ = Duration.ofSeconds(5).toNanos();

    private record Keys(long epoch, Map<String, ECPublicKey> byId, long at) {}

    /** @param epoch the epoch that S02 states with its key set; never learned from a context */
    public record Trusted(ECPublicKey key, long epoch, Instant now) {}

    private final KeySource source;
    private final RemoteClock clock;
    private final LongSupplier monotonic;
    private final long floor;
    private volatile Keys keys;
    private long lastRead;
    private boolean read;

    public KeySet(KeySource source, RemoteClock clock, LongSupplier monotonic, long epochFloor) {
        this.source = source;
        this.clock = clock;
        this.monotonic = monotonic;
        this.floor = epochFloor;
    }

    /** Reads the set now. A failure keeps what is held. */
    public synchronized void refresh() {
        long sent = monotonic.getAsLong();
        lastRead = sent;
        read = true;
        try {
            KeySource.Answer answer = source.fetch();
            long received = monotonic.getAsLong();
            clock.measured(sent, received, answer.time());
            Map<String, ECPublicKey> byId = new HashMap<>();
            for (Map<String, Object> jwk : answer.keys()) {
                ECKey key = ECKey.parse(jwk);
                if (key.isPrivate() || !Curve.P_256.equals(key.getCurve()) || key.getKeyID() == null) {
                    throw new IllegalStateException("The key set holds an unusable key");
                }
                byId.put(key.getKeyID(), key.toECPublicKey());
            }
            keys = new Keys(answer.epoch(), Map.copyOf(byId), received);
        } catch (ParseException | JOSEException | RuntimeException unusable) {
            LOG.warn(
                    "The key set of S02 could not be read: {}",
                    unusable.getClass().getSimpleName());
        }
    }

    /** The key of this identifier with the epoch and the time of S02. */
    public Trusted trusted(String keyId) {
        if (find(keyId).isEmpty()) {
            readAgain();
        }
        ECPublicKey key = find(keyId).orElseThrow(() -> new ContextRefused("KEY"));
        Keys current = keys;
        if (current.epoch() < floor) {
            throw new ContextRefused("EPOCH_BELOW_FLOOR");
        }
        Instant now = clock.now().orElseThrow(() -> new ContextRefused("CLOCK"));
        return new Trusted(key, current.epoch(), now);
    }

    private synchronized void readAgain() {
        if (!read || monotonic.getAsLong() - lastRead >= EXTRA_READ) {
            refresh();
        }
    }

    private Optional<ECPublicKey> find(String keyId) {
        Keys current = keys;
        if (current == null || monotonic.getAsLong() - current.at() > KEEP) {
            return Optional.empty();
        }
        return Optional.ofNullable(current.byId().get(keyId));
    }
}
