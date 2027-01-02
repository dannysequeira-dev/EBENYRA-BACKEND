package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Policies;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.ActivationConditions;
import com.ebenyra.tenancypolicy.domain.Book;
import com.ebenyra.tenancypolicy.domain.BookState;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.EffectivePolicy;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.Principal;
import com.ebenyra.tenancypolicy.domain.Tenant;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The changes of a book that take two people: operator, jurisdiction, realm, products, activation, closure. */
public class BookService {

    /** How old an answer of another service may be when a command uses it. */
    static final long ANSWER_LIFE_NANOS = 10_000_000_000L;

    private static final Set<String> PRODUCTS = Set.of("sportsbook", "casino");
    private static final String BOOK = "BOOK";

    private final Commands commands;
    private final Organization organization;
    private final Records records;
    private final Policies policies;
    private final PolicyReader reader;
    private final TransactionContext context;
    private final DirectoryWriter directory;
    private final ChangeLedger changes;
    private final Facts facts;
    private final AdministratorDirectory administrators;
    private final Set<String> workloads;

    public BookService(
            Commands commands,
            Organization organization,
            Records records,
            Policies policies,
            PolicyReader reader,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            AdministratorDirectory administrators,
            Set<String> workloads) {
        this.commands = commands;
        this.organization = organization;
        this.records = records;
        this.policies = policies;
        this.reader = reader;
        this.context = context;
        this.directory = directory;
        this.changes = changes;
        this.facts = facts;
        this.administrators = administrators;
        this.workloads = Set.copyOf(workloads);
    }

    public Answer requestOperator(Command command, UUID tenantId, UUID bookId, UUID operatorId, Long expectedVersion) {
        command.actor().require("tenancy:org.write");
        command.actor().requireTenant(tenantId);
        required(operatorId, "operatorId");
        return request(
                command, ChangeAction.BOOK_OPERATOR, tenantId, bookId, expectedVersion, operatorId.toString(), book -> {
                    requireActiveOperator(tenantId, operatorId);
                    return new Object[] {"operatorId", operatorId};
                });
    }

    public Answer requestJurisdiction(
            Command command, UUID tenantId, UUID bookId, String jurisdiction, Long expectedVersion) {
        configurer(command.actor(), tenantId, bookId);
        String code = new BundleRef(com.ebenyra.tenancypolicy.domain.Level.JURISDICTION, jurisdiction).reference();
        return request(command, ChangeAction.BOOK_JURISDICTION, tenantId, bookId, expectedVersion, code, book ->
                new Object[] {"jurisdiction", code});
    }

    public Answer requestProducts(
            Command command, UUID tenantId, UUID bookId, Map<String, Boolean> products, Long expectedVersion) {
        configurer(command.actor(), tenantId, bookId);
        if (products == null
                || products.isEmpty()
                || !PRODUCTS.containsAll(products.keySet())
                || products.values().stream().anyMatch(Objects::isNull)) {
            throw Problem.invalid("INVALID_REQUEST", "products must state known products");
        }
        String declared = new TreeMap<>(products)
                .entrySet().stream()
                        .map(entry -> entry.getKey() + "=" + entry.getValue())
                        .collect(Collectors.joining(","));
        return request(command, ChangeAction.BOOK_PRODUCTS, tenantId, bookId, expectedVersion, declared, book ->
                new Object[] {"products", declared});
    }

    public Answer requestRealm(Command command, UUID tenantId, UUID bookId, UUID realmId, Long expectedVersion) {
        configurer(command.actor(), tenantId, bookId);
        required(realmId, "realmId");
        return request(
                command, ChangeAction.BOOK_REALM, tenantId, bookId, expectedVersion, realmId.toString(), book -> {
                    requireRealm(book, realmId);
                    return new Object[] {"realmId", realmId};
                });
    }

    /** Activation and reactivation. An unmet condition is named at the request and judged again at the decision. */
    public Answer requestActivation(Command command, UUID tenantId, UUID bookId, Long expectedVersion) {
        command.actor().require("tenancy:book.activate");
        command.actor().requireBook(tenantId, bookId);
        AdministratorDirectory.Count count =
                administrators.usable(tenantId, command.actor().name());
        return request(command, ChangeAction.BOOK_ACTIVATION, tenantId, bookId, expectedVersion, "", book -> {
            requireActivatable(book);
            Instant now = context.now();
            requireReady(
                    organization.tenant(tenantId).orElseThrow(Problem::notFound),
                    book,
                    records.operatorAt(bookId, now),
                    records.jurisdictionAt(bookId, now),
                    reader.effective(tenantId, bookId, null, now),
                    count);
            return new Object[0];
        });
    }

    public Answer requestClosure(Command command, UUID tenantId, UUID bookId, Long expectedVersion) {
        command.actor().require("tenancy:book.activate");
        command.actor().requireBook(tenantId, bookId);
        return request(command, ChangeAction.BOOK_CLOSURE, tenantId, bookId, expectedVersion, "", book -> {
            requireClosable(book);
            return new Object[0];
        });
    }

    private Answer request(
            Command command,
            ChangeAction action,
            UUID tenantId,
            UUID bookId,
            Long expectedVersion,
            String said,
            Function<Book, Object[]> content) {
        // What the request says is part of the payload of the key.
        List<Object> fields = List.of(action.name(), tenantId, bookId, String.valueOf(expectedVersion), said);
        return commands.run(command, tenantId, fields, () -> {
            Book book = organization.book(tenantId, bookId).orElseThrow(Problem::notFound);
            OrganizationService.expect(expectedVersion, book.version());
            Object[] stated0 = content.apply(book);
            Object[] all = new Object[stated0.length + 2];
            System.arraycopy(stated0, 0, all, 0, stated0.length);
            all[stated0.length] = "expectedVersion";
            all[stated0.length + 1] = expectedVersion;
            return changes.open(command, action, tenantId, bookId, all);
        });
    }

    Answer apply(Command command, ChangeRequest change, AdministratorDirectory.Count count) {
        return switch (change.action()) {
            case BOOK_OPERATOR -> assignOperator(command, change);
            case BOOK_ACTIVATION -> activate(command, change, count);
            case BOOK_JURISDICTION, BOOK_PRODUCTS, BOOK_REALM, BOOK_CLOSURE -> alter(command, change);
            default -> throw new IllegalStateException("Not a change of a book: " + change.action());
        };
    }

    private Answer alter(Command command, ChangeRequest change) {
        UUID tenantId = change.tenantId();
        UUID bookId = change.bookId();
        organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
        Book book = organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
        OrganizationService.expect(change, book.version());
        Book next;
        String fact;
        boolean usable = false;
        switch (change.action()) {
            case BOOK_JURISDICTION -> {
                // The interval starts after the head lock: no earlier answer of the directory is contradicted.
                directory.lock();
                Instant from = context.now();
                records.bindJurisdiction(
                        tenantId,
                        bookId,
                        change.content().get("jurisdiction"),
                        from,
                        command.actor().name());
                next = book.touched();
                fact = "JurisdictionChanged";
            }
            case BOOK_PRODUCTS -> {
                Map<String, Boolean> products = new LinkedHashMap<>();
                Stream.of(change.content().get("products").split(","))
                        .map(pair -> pair.split("=", 2))
                        .forEach(pair -> products.put(pair[0], Boolean.valueOf(pair[1])));
                records.declareProducts(tenantId, bookId, products);
                next = book.touched();
                fact = "BookProductsChanged";
            }
            case BOOK_REALM -> {
                UUID realm = UUID.fromString(change.content().get("realmId"));
                requireRealm(book, realm);
                if (records.realm(tenantId).isEmpty()) {
                    records.addRealm(tenantId, realm);
                }
                next = book.withRealm(realm);
                fact = "BookRealmAssigned";
            }
            default -> {
                requireClosable(book);
                BookState closed = book.state() == BookState.DRAFT ? BookState.CLOSED : BookState.CLOSING;
                next = book.with(closed, book.confirmedEpoch());
                fact = closed == BookState.CLOSED ? "BookDiscarded" : "BookClosingStarted";
                usable = true;
            }
        }
        if (book.state() == BookState.ACTIVE
                && (change.action() == ChangeAction.BOOK_JURISDICTION
                        || change.action() == ChangeAction.BOOK_PRODUCTS)) {
            requireStillResolved(tenantId, bookId);
        }
        organization.save(next);
        facts.record(command, fact, BOOK, bookId, next.version(), tenantId);
        directory.book(tenantId, bookId, usable);
        return answer(next);
    }

    private Answer assignOperator(Command command, ChangeRequest change) {
        UUID tenantId = change.tenantId();
        UUID bookId = change.bookId();
        UUID operatorId = UUID.fromString(change.content().get("operatorId"));
        organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
        Optional<UUID> current = records.operatorAt(bookId, context.now());
        Stream.concat(current.stream(), Stream.of(operatorId))
                .distinct()
                .sorted()
                .forEach(id -> organization.lockOperator(tenantId, id, false).orElseThrow(Problem::notFound));
        Book book = organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
        Instant now = context.now();
        if (!records.operatorAt(bookId, now).equals(current)) {
            throw new StartOver();
        }
        OrganizationService.expect(change, book.version());
        requireActiveOperator(tenantId, operatorId);
        directory.lock();
        records.assignOperator(
                tenantId, bookId, operatorId, context.now(), command.actor().name());
        // The new operator brings its own policy: an active book is not moved to one that would not activate.
        if (book.state() == BookState.ACTIVE) {
            requireStillResolved(tenantId, bookId);
        }
        Book next = book.touched();
        organization.save(next);
        facts.record(command, "BookOperatorChanged", BOOK, bookId, next.version(), tenantId, "operatorId", operatorId);
        directory.book(tenantId, bookId, true);
        return answer(next);
    }

    /**
     * Tenant, operator and bundles are shared-locked and the book is locked for update, so that a suspension or a
     * publication cannot slip in between. Which operator and bundles matter is known from the book: after the book is
     * locked they are read again, and the command starts over if they changed.
     */
    private Answer activate(Command command, ChangeRequest change, AdministratorDirectory.Count count) {
        UUID tenantId = change.tenantId();
        UUID bookId = change.bookId();
        Tenant tenant = organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
        Instant seen = context.now();
        Optional<UUID> operatorId = records.operatorAt(bookId, seen);
        operatorId.ifPresent(id -> organization.lockOperator(tenantId, id, false));
        List<BundleRef> bundles = reader.bundles(tenantId, bookId, null, seen);
        for (BundleRef bundle : bundles) {
            policies.lockBundle(
                    bundle,
                    switch (bundle.level()) {
                        case PLATFORM, JURISDICTION -> new Policies.Owner(null, null, null, null);
                        case OPERATOR -> new Policies.Owner(tenantId, operatorId.orElseThrow(), null, null);
                        case BOOK -> new Policies.Owner(tenantId, null, bookId, null);
                        default -> new Policies.Owner(tenantId, null, null, null);
                    },
                    false);
        }
        Book book = organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
        Instant now = context.now();
        if (!records.operatorAt(bookId, now).equals(operatorId)
                || !reader.bundles(tenantId, bookId, null, now).equals(bundles)) {
            throw new StartOver();
        }
        OrganizationService.expect(change, book.version());
        requireActivatable(book);
        requireReady(
                tenant, book, operatorId, records.jurisdictionAt(bookId, now), reader.resolve(bundles, now), count);
        boolean first = !book.everActivated();
        Book next = book.with(BookState.ACTIVE, context.epochs().security());
        organization.save(next);
        facts.record(command, "BookActivated", BOOK, bookId, next.version(), tenantId, "firstActivation", first);
        directory.book(tenantId, bookId, true);
        return answer(next);
    }

    /** An active book keeps a resolved policy and a product that may be offered. */
    private void requireStillResolved(UUID tenantId, UUID bookId) {
        EffectivePolicy policy = reader.effective(tenantId, bookId, null, context.now());
        if (!policy.unresolved().isEmpty()) {
            throw Problem.conflict(
                    "POLICY_UNRESOLVED", "The change leaves " + String.join(",", policy.unresolved()) + " unresolved");
        }
        if (!offers(bookId, policy)) {
            throw Problem.conflict("BOOK_NOT_READY", "Unmet: NO_AVAILABLE_PRODUCT");
        }
    }

    private boolean offers(UUID bookId, EffectivePolicy policy) {
        return records.products(bookId).entrySet().stream()
                .anyMatch(entry -> entry.getValue()
                        && "true".equals(policy.values().get("product." + entry.getKey() + ".available")));
    }

    private void requireReady(
            Tenant tenant,
            Book book,
            Optional<UUID> operatorId,
            Optional<String> jurisdiction,
            EffectivePolicy policy,
            AdministratorDirectory.Count count) {
        long epoch = context.epochs().security();
        boolean operatorActive = operatorId
                .flatMap(id -> organization.operator(book.tenantId(), id))
                .filter(operator -> operator.state() == PartyState.ACTIVE)
                .isPresent();
        boolean product = offers(book.id(), policy);
        boolean fresh = System.nanoTime() - count.sentAtNanos() <= ANSWER_LIFE_NANOS;
        Set<String> attested = records.attested(book.id(), epoch);
        List<String> unmet = ActivationConditions.unmet(new ActivationConditions.Facts(
                tenant.state() == TenantState.ACTIVE && tenant.confirmedEpoch() == epoch,
                operatorActive,
                book.realmId() != null,
                jurisdiction.isPresent(),
                policy.unresolved(),
                product,
                fresh ? count.usable() : OptionalInt.empty(),
                workloads.stream()
                        .filter(workload -> !attested.contains(workload))
                        .sorted()
                        .toList()));
        if (!unmet.isEmpty()) {
            throw Problem.conflict("BOOK_NOT_READY", "Unmet: " + String.join("; ", unmet));
        }
    }

    private void requireActivatable(Book book) {
        boolean unconfirmed = book.state() == BookState.ACTIVE
                && book.confirmedEpoch() < context.epochs().security();
        if (book.state() != BookState.DRAFT && book.state() != BookState.SUSPENDED && !unconfirmed) {
            throw Problem.conflict("INVALID_STATE", "The book cannot be activated from this state");
        }
    }

    private static void requireClosable(Book book) {
        if (book.state() == BookState.CLOSING || book.state() == BookState.CLOSED) {
            throw Problem.conflict("INVALID_STATE", "The book is already closing or closed");
        }
    }

    private void requireActiveOperator(UUID tenantId, UUID operatorId) {
        if (organization
                        .operator(tenantId, operatorId)
                        .orElseThrow(Problem::notFound)
                        .state()
                != PartyState.ACTIVE) {
            throw Problem.conflict("INVALID_STATE", "The operator is not active");
        }
    }

    private void requireRealm(Book book, UUID realm) {
        if (book.everActivated()) {
            throw Problem.conflict("REALM_FIXED", "The realm is fixed after the first activation");
        }
        if (records.realm(book.tenantId())
                .filter(existing -> !existing.equals(realm))
                .isPresent()) {
            throw Problem.conflict("REALM_MISMATCH", "The tenant has another player realm");
        }
    }

    private static void configurer(Principal actor, UUID tenantId, UUID bookId) {
        actor.require("tenancy:book.configure");
        actor.requireBook(tenantId, bookId);
    }

    private static void required(Object value, String name) {
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", name + " is required");
        }
    }

    private static Answer answer(Book book) {
        return Answer.done("bookId", book.id(), "state", book.state(), "version", book.version());
    }
}
