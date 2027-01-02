package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.DirectorySource;
import com.ebenyra.identity.application.port.DirectoryWitness;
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
    private final DirectoryWitness witness;
    /** What was read before this process started; the first read passes through it. */
    private DirectoryWitness.Mark seen;

    private boolean recalled;
    private final Clock clock;
    private final LongSupplier monotonic;
    private final Duration maxAge;

    private Copy progress = new Copy(0, 0, null, Map.of());
    private long highestEpoch;
    private volatile Fresh fresh;
    private volatile boolean differs;

    public Directory(DirectorySource source, Clock clock, LongSupplier monotonic, Duration maxAge) {
        this(source, clock, monotonic, maxAge, DirectoryWitness.NONE);
    }

    public Directory(
            DirectorySource source, Clock clock, LongSupplier monotonic, Duration maxAge, DirectoryWitness witness) {
        this.witness = witness;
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
            if (!recalled) {
                seen = witness.read().orElse(null);
                recalled = true;
            }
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
            // A history of the same epoch that ends before what was seen is a restored one.
            if (seen != null
                    && (progress.epoch() < seen.epoch()
                            || (progress.epoch() == seen.epoch() && progress.position() < seen.position()))) {
                differ();
                return;
            }
            seen = null;
            witness.save(new DirectoryWitness.Mark(progress.epoch(), progress.position(), progress.digest()));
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
            if (seen != null
                    && page.epoch() == seen.epoch()
                    && position == seen.position()
                    && !expected.equals(seen.digest())) {
                return differ();
            }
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
        Map<UUID, Entry> records = current().records();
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

    /** A book as the directory states it; usable states only, no policy. */
    record Book(UUID tenantId, UUID operatorId, UUID realmId, String usableState, boolean confirmed) {}

    /**
     * The books of a tenant.
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem when the copy is stale
     */
    java.util.List<UUID> books(UUID tenantId) {
        return current().records().entrySet().stream()
                .filter(entry -> "BOOK".equals(entry.getValue().type())
                        && tenantId.toString().equals(entry.getValue().fields().get("tenantId")))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    /**
     * Whether a book of the tenant ever left the draft state: such a tenant carries the administration mark.
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem when the copy is stale
     */
    boolean everActivated(UUID tenantId) {
        return current().records().values().stream()
                .anyMatch(entry -> "BOOK".equals(entry.type())
                        && tenantId.toString().equals(entry.fields().get("tenantId"))
                        && entry.fields().containsKey("state")
                        && !"DRAFT".equals(entry.fields().get("state")));
    }

    /**
     * Empty when the directory does not know the book; nothing is asked of S01 for it (F012-06).
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem when the copy is stale
     */
    Optional<Book> book(UUID bookId) {
        Map<String, String> book = fields(current().records(), "BOOK", bookId.toString());
        if (book.get("tenantId") == null) {
            return Optional.empty();
        }
        return Optional.of(new Book(
                UUID.fromString(book.get("tenantId")),
                uuid(book.get("operatorId")),
                uuid(book.get("realmId")),
                book.getOrDefault("usableState", ""),
                "true".equals(book.get("confirmed"))));
    }

    /**
     * The state of a tenant, UNCONFIRMED when it was not confirmed in the present epoch.
     *
     * @throws com.ebenyra.common.domain.exceptions.Problem when the copy is stale
     */
    Optional<String> tenantState(UUID tenantId) {
        Copy copy = current();
        Map<String, String> tenant = fields(copy.records(), "TENANT", tenantId.toString());
        if (tenant.get("state") == null) {
            return Optional.empty();
        }
        boolean confirmed = Long.toString(copy.epoch()).equals(tenant.get("confirmedEpoch"));
        return Optional.of(confirmed ? tenant.get("state") : "UNCONFIRMED");
    }

    private Copy current() {
        Fresh current = fresh;
        if (current == null || monotonic.getAsLong() - current.sentAt() > maxAge.toNanos()) {
            throw Refusals.authority();
        }
        return current.copy();
    }

    private static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }

    private static Map<String, String> fields(Map<UUID, Entry> records, String type, String id) {
        Entry entry = id == null ? null : records.get(UUID.fromString(id));
        return entry == null || !type.equals(entry.type()) ? Map.of() : entry.fields();
    }
}
