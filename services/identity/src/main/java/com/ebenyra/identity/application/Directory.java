package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.DirectorySource;
import com.ebenyra.identity.domain.BookAccess;
import com.ebenyra.identity.domain.Canonical;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The copy of the directory of S01 (F012-06). It is refreshed in the background only, verifies the chain, and its age
 * counts on the monotonic clock from the sending of the request that fixed the watermark. A copy that is older than the
 * limit denies; nothing is fetched within the request of a caller.
 */
public class Directory {

    private static final Logger LOG = LoggerFactory.getLogger(Directory.class);

    private record Entry(String type, Map<String, String> fields) {}

    /** @param epoch 0 before the first answer */
    private record Copy(long epoch, long position, String digest, Map<UUID, Entry> records) {}

    private record Fresh(Copy copy, long sentAt) {}

    private final DirectorySource source;
    private final Clock clock;
    private final LongSupplier monotonic;
    private final Duration maxAge;

    private Copy progress = new Copy(0, 0, null, Map.of());
    private long highestEpoch;
    private volatile Fresh fresh;
    private volatile boolean differs;

    public Directory(DirectorySource source, Clock clock, LongSupplier monotonic, Duration maxAge) {
        this.source = source;
        this.clock = clock;
        this.monotonic = monotonic;
        this.maxAge = maxAge;
    }

    /** True when S01 showed another history than the one already read. The copy is then never renewed again. */
    public boolean differs() {
        return differs;
    }

    public synchronized void refresh() {
        if (differs) {
            return;
        }
        try {
            long sentAt = monotonic.getAsLong();
            Long until = null;
            boolean more = true;
            while (more) {
                DirectorySource.Page page =
                        source.read(progress.epoch() == 0 ? null : progress.epoch(), progress.position(), until);
                if (until == null) {
                    until = page.watermark();
                }
                if (!apply(page, until)) {
                    return;
                }
                more = progress.position() < until;
            }
            fresh = new Fresh(progress, sentAt);
        } catch (DirectorySource.PositionExpired expired) {
            progress = new Copy(0, 0, null, Map.of());
        } catch (RuntimeException unavailable) {
            LOG.warn(
                    "The directory could not be read: {}",
                    unavailable.getClass().getSimpleName());
        }
    }

    private boolean apply(DirectorySource.Page page, long until) {
        boolean start = progress.epoch() == 0;
        String held = start ? Canonical.origin(page.epoch()) : progress.digest();
        if (page.epoch() < highestEpoch
                || until < progress.position()
                || !held.equals(page.afterDigest())
                || (page.changes().isEmpty() && progress.position() < until)) {
            return differ();
        }
        Map<UUID, Entry> records = new HashMap<>(progress.records());
        long position = progress.position();
        String digest = held;
        for (DirectorySource.Change change : page.changes()) {
            String expected = Canonical.chain(
                    digest,
                    page.epoch(),
                    change.position(),
                    change.recordType(),
                    change.recordId().toString(),
                    change.record());
            if (change.position() != position + 1 || !expected.equals(change.digest())) {
                return differ();
            }
            position = change.position();
            digest = expected;
            records.put(change.recordId(), new Entry(change.recordType(), change.record()));
        }
        if (position == until && !digest.equals(page.watermarkDigest())) {
            return differ();
        }
        highestEpoch = page.epoch();
        progress = new Copy(page.epoch(), position, digest, records);
        return true;
    }

    private boolean differ() {
        differs = true;
        fresh = null;
        LOG.error("The directory shows another history than the one read before: every book is denied");
        return false;
    }

    /** Seconds since the copy was confirmed, or -1 when there is none. */
    public long ageSeconds() {
        Fresh current = fresh;
        return current == null
                ? -1
                : Duration.ofNanos(monotonic.getAsLong() - current.sentAt()).toSeconds();
    }

    /**
     * The book behind a host; empty when no usable binding exists.
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem when the copy is stale
     */
    Optional<BookAccess> resolve(String host) {
        Fresh current = fresh;
        if (current == null || monotonic.getAsLong() - current.sentAt() > maxAge.toNanos()) {
            throw Refusals.authority();
        }
        Map<UUID, Entry> records = current.copy().records();
        for (Map.Entry<UUID, Entry> candidate : records.entrySet()) {
            Map<String, String> domain = candidate.getValue().fields();
            if (!"DOMAIN".equals(candidate.getValue().type())
                    || !host.equals(domain.get("host"))
                    || !("VERIFIED".equals(domain.get("state")) || "FAILING".equals(domain.get("state")))) {
                continue;
            }
            Map<String, String> brand = fields(records, "BRAND", domain.get("brandId"));
            if (!"ACTIVE".equals(brand.get("state"))) {
                return Optional.empty();
            }
            Map<String, String> book = fields(records, "BOOK", brand.get("bookId"));
            if (book.get("realmId") == null) {
                return Optional.empty();
            }
            return Optional.of(new BookAccess(
                    UUID.fromString(book.get("tenantId")),
                    UUID.fromString(brand.get("bookId")),
                    UUID.fromString(book.get("realmId")),
                    candidate.getKey(),
                    host,
                    book.getOrDefault("usableState", ""),
                    BookAccess.policy(book, clock.instant())));
        }
        return Optional.empty();
    }

    private static Map<String, String> fields(Map<UUID, Entry> records, String type, String id) {
        Entry entry = id == null ? null : records.get(UUID.fromString(id));
        return entry == null || !type.equals(entry.type()) ? Map.of() : entry.fields();
    }
}
