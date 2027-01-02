package com.ebenyra.tenancypolicy.application;

import com.ebenyra.tenancypolicy.application.port.Journal;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Brand;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.Canonical;
import com.ebenyra.tenancypolicy.domain.DomainBinding;
import com.ebenyra.tenancypolicy.domain.EffectivePolicy;
import com.ebenyra.tenancypolicy.domain.Operator;
import com.ebenyra.tenancypolicy.domain.Tenant;
import com.ebenyra.tenancypolicy.domain.UsableState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Appends the whole current state of an entity to the chained directory, under the lock of its head, in the
 * transaction of the change. Publication fences are written under the same lock (F012-02, F012-06).
 */
public class DirectoryWriter {

    static final String TENANT = "TENANT";
    static final String OPERATOR = "OPERATOR";
    static final String BOOK = "BOOK";
    static final String BRAND = "BRAND";
    static final String DOMAIN = "DOMAIN";

    private final Organization organization;
    private final Records records;
    private final Journal journal;
    private final TransactionContext context;
    private final PolicyReader policies;

    public DirectoryWriter(
            Organization organization,
            Records records,
            Journal journal,
            TransactionContext context,
            PolicyReader policies) {
        this.organization = organization;
        this.records = records;
        this.journal = journal;
        this.context = context;
        this.policies = policies;
    }

    /**
     * Holds the head of the directory until the transaction ends. A command that selects what it has to rewrite, or
     * states from when an interval holds, does it after this.
     */
    void lock() {
        journal.lockHead();
    }

    void tenant(UUID tenantId) {
        journal.lockHead();
        Tenant tenant = organization.tenant(tenantId).orElseThrow();
        append(
                TENANT,
                tenantId,
                tenantId,
                Answer.map(
                        "state",
                        tenant.state(),
                        "version",
                        tenant.version(),
                        "confirmedEpoch",
                        tenant.confirmedEpoch()));
    }

    void operator(UUID tenantId, UUID id) {
        journal.lockHead();
        Operator operator = organization.operator(tenantId, id).orElseThrow();
        append(
                OPERATOR,
                id,
                tenantId,
                Answer.map("tenantId", tenantId, "state", operator.state(), "version", operator.version()));
    }

    void brand(UUID tenantId, UUID id) {
        journal.lockHead();
        Brand brand = organization.brand(tenantId, id).orElseThrow();
        append(
                BRAND,
                id,
                tenantId,
                Answer.map(
                        "tenantId",
                        tenantId,
                        "bookId",
                        brand.bookId(),
                        "state",
                        brand.state(),
                        "version",
                        brand.version()));
    }

    void domain(UUID tenantId, UUID id) {
        journal.lockHead();
        DomainBinding binding = organization.domain(tenantId, id).orElseThrow();
        append(
                DOMAIN,
                id,
                tenantId,
                Answer.map(
                        "tenantId",
                        tenantId,
                        "host",
                        binding.host(),
                        "brandId",
                        binding.brandId(),
                        "state",
                        binding.state(),
                        "version",
                        binding.version()));
    }

    /** One book; see {@link #books}. */
    void book(UUID tenantId, UUID bookId, boolean raiseFence) {
        books(List.of(new Records.Owned(tenantId, bookId)), raiseFence);
    }

    /**
     * Appends the books in a fixed number of reads and writes, however many they are.
     *
     * @param raiseFence true for every change of a usable state: the publication version of each book goes up
     */
    void books(List<Records.Owned> owned, boolean raiseFence) {
        Journal.Head head = journal.lockHead();
        if (owned.isEmpty()) {
            return;
        }
        long epoch = context.epochs().security();
        Instant now = context.now();
        List<Records.BookView> views =
                records.bookViews(owned.stream().map(Records.Owned::id).toList(), now);
        Set<String> keys = new LinkedHashSet<>();
        views.forEach(view -> bundles(view).forEach(bundle -> keys.add(bundle.key())));
        var timeline = policies.timeline(List.copyOf(keys), now);

        List<Records.Fence> raised = new ArrayList<>();
        List<Journal.Appended> appended = new ArrayList<>();
        long position = head.position();
        String digest = head.digest();
        for (Records.BookView view : views) {
            boolean confirmed = view.tenantConfirmedEpoch() == epoch && view.confirmedEpoch() == epoch;
            UsableState usable = UsableState.of(view.tenantState(), view.operatorState(), view.state(), confirmed);
            long publication = view.fenceVersion();
            String publicationState = view.fenceState();
            if (raiseFence) {
                publication++;
                publicationState = usable == UsableState.ACTIVE ? "OPEN" : "BLOCKED";
                raised.add(new Records.Fence(view.tenantId(), view.bookId(), epoch, publication, publicationState));
            }
            Map<String, String> record = new TreeMap<>(Answer.map(
                    "tenantId",
                    view.tenantId(),
                    "state",
                    view.state(),
                    "usableState",
                    usable,
                    "confirmed",
                    confirmed,
                    "version",
                    view.version(),
                    "operatorId",
                    view.operatorId(),
                    "realmId",
                    view.realmId(),
                    "jurisdiction",
                    view.jurisdiction(),
                    "publicationVersion",
                    publication,
                    "publicationState",
                    publicationState));
            view.products()
                    .forEach((product, declared) -> record.put("product." + product, Boolean.toString(declared)));
            List<BundleRef> bundles = bundles(view);
            policy(record, "policy.", PolicyReader.resolve(timeline, bundles, now));
            // The later instants at which the answer for the book, as it stands now, changes.
            TreeSet<Instant> boundaries = new TreeSet<>();
            bundles.forEach(bundle -> {
                var live = timeline.get(bundle.key());
                if (live != null) {
                    boundaries.addAll(live.tailMap(now, false).keySet());
                }
            });
            int index = 0;
            for (Instant from : boundaries) {
                String prefix = "schedule." + index++ + ".";
                record.put(prefix + "from", from.toString());
                policy(record, prefix, PolicyReader.resolve(timeline, bundles, from));
            }
            position++;
            String next = Canonical.chain(
                    digest, head.epoch(), position, BOOK, view.bookId().toString(), record);
            appended.add(new Journal.Appended(
                    new Journal.Entry(position, BOOK, view.bookId(), record, next), view.tenantId(), digest));
            digest = next;
        }
        if (!raised.isEmpty()) {
            records.moveFences(raised);
        }
        journal.append(new Journal.Head(head.epoch(), position, digest), appended);
    }

    private static List<BundleRef> bundles(Records.BookView view) {
        return PolicyReader.bundles(view.tenantId(), view.bookId(), view.jurisdiction(), view.operatorId());
    }

    private static void policy(Map<String, String> record, String prefix, EffectivePolicy policy) {
        policy.fields().forEach((name, value) -> record.put(prefix + name, value));
    }

    private void append(String type, UUID id, UUID tenantId, Map<String, String> record) {
        Journal.Head head = journal.lockHead();
        long position = head.position() + 1;
        String digest = Canonical.chain(head.digest(), head.epoch(), position, type, id.toString(), record);
        journal.append(
                new Journal.Head(head.epoch(), position, digest),
                List.of(new Journal.Appended(
                        new Journal.Entry(position, type, id, record, digest), tenantId, head.digest())));
    }
}
