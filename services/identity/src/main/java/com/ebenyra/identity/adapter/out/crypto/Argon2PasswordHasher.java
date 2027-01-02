package com.ebenyra.identity.adapter.out.crypto;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.domain.Audience;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/**
 * Argon2id through the encoder of Spring Security. Memory is used on purpose, so the number of concurrent hashes is
 * fixed and split: staff have their places and no more, players have the others, so that neither flood starves the
 * other, and one tenant cannot take all of those of players. A request that finds no place within the wait is refused; a
 * weaker hash is never used.
 */
public final class Argon2PasswordHasher implements PasswordHasher {

    public static final int MINIMUM_MEMORY_KIB = 19_456;
    public static final int MINIMUM_ITERATIONS = 2;
    private static final int QUEUE_LIMIT = 64;

    private final Argon2PasswordEncoder encoder;
    private final Semaphore staff;
    private final Semaphore players;
    private final int perRealm;
    private final int places;
    private final Map<UUID, Semaphore> realms = new ConcurrentHashMap<>();
    private final Duration wait;
    private final String absent;

    public Argon2PasswordHasher(
            int memoryKib, int iterations, int parallelism, int permits, int staffReserved, Duration wait) {
        if (memoryKib < MINIMUM_MEMORY_KIB || iterations < MINIMUM_ITERATIONS || parallelism < 1) {
            throw new IllegalStateException("Argon2id parameters are below 19456 KiB and 2 iterations");
        }
        if (staffReserved < 1 || permits - staffReserved < 2) {
            throw new IllegalStateException("Hashing needs a reserved staff place and two places for players");
        }
        this.encoder = new Argon2PasswordEncoder(16, 32, parallelism, memoryKib, iterations);
        this.staff = new Semaphore(staffReserved, true);
        this.players = new Semaphore(permits - staffReserved, true);
        this.perRealm = permits - staffReserved - 1;
        this.places = permits;
        this.wait = wait;
        this.absent = encoder.encode("no subject has this password");
    }

    @Override
    public String hash(String password, Audience audience, UUID realmId) {
        return bounded(audience, realmId, () -> encoder.encode(password));
    }

    @Override
    public boolean matches(String password, String encoded, Audience audience, UUID realmId) {
        boolean matched =
                bounded(audience, realmId, () -> encoder.matches(password, encoded == null ? absent : encoded));
        return encoded != null && matched;
    }

    @Override
    public boolean outdated(String encoded) {
        return encoder.upgradeEncoding(encoded);
    }

    /**
     * The processor time of the cheapest of three single verifications, times the places that share one processor.
     * Processor time shows the cost of the parameters and not the load of the host at the start.
     */
    @Override
    public Duration slowest() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long cheapest = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = threads.getCurrentThreadCpuTime();
            encoder.matches("calibration", absent);
            cheapest = Math.min(cheapest, threads.getCurrentThreadCpuTime() - start);
        }
        int processors = Runtime.getRuntime().availableProcessors();
        return Duration.ofNanos(cheapest).multipliedBy((places + processors - 1) / processors);
    }

    private <T> T bounded(Audience audience, UUID realmId, Supplier<T> work) {
        long deadline = System.nanoTime() + wait.toNanos();
        if (audience == Audience.STAFF) {
            return within(staff, deadline, work);
        }
        Semaphore realm =
                realms.computeIfAbsent(realmId == null ? new UUID(0, 0) : realmId, id -> new Semaphore(perRealm, true));
        return within(realm, deadline, () -> within(players, deadline, work));
    }

    private static <T> T within(Semaphore places, long deadline, Supplier<T> work) {
        try {
            if (places.getQueueLength() >= QUEUE_LIMIT
                    || !places.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                throw busy();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw busy();
        }
        try {
            return work.get();
        } finally {
            places.release();
        }
    }

    private static Problem busy() {
        return new Problem(ErrorKind.UNAVAILABLE, "BUSY", "Sign-in is busy; try again", true);
    }
}
