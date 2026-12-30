package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.tenancypolicy.application.port.Organization;
import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Book;
import com.ebenyra.tenancypolicy.domain.BookState;
import com.ebenyra.tenancypolicy.domain.Brand;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.Operator;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.Tenant;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Tenants, operators, new books, brands, capital pools, rollout attestations and suspensions. */
public class OrganizationService {

    private final Commands commands;
    private final Organization organization;
    private final Records records;
    private final TransactionContext context;
    private final DirectoryWriter directory;
    private final ChangeLedger changes;
    private final Facts facts;
    private final Set<String> workloads;
    private final BookLimits limits;

    public OrganizationService(
            Commands commands,
            Organization organization,
            Records records,
            TransactionContext context,
            DirectoryWriter directory,
            ChangeLedger changes,
            Facts facts,
            Set<String> workloads,
            BookLimits limits) {
        this.commands = commands;
        this.organization = organization;
        this.records = records;
        this.context = context;
        this.directory = directory;
        this.changes = changes;
        this.facts = facts;
        this.workloads = Set.copyOf(workloads);
        this.limits = limits;
    }

    /**
     * The most books of one tenant and of the deployment. The total keeps every suspension, publication and reseed
     * within one transaction, and is never above what one publication rewrites.
     */
    public record BookLimits(int perTenant, int total) {
        public BookLimits {
            if (perTenant < 1 || total < perTenant || total > PolicyService.MAX_BOOKS) {
                throw new IllegalStateException(
                        "Book limits must be 1 <= per tenant <= total <= " + PolicyService.MAX_BOOKS);
            }
        }
    }

    public Answer createTenant(Command command, UUID tenantId, String name) {
        platformTenant(command.actor(), tenantId);
        requireName(name);
        return commands.run(command, tenantId, List.of("tenant.create", tenantId, name), () -> {
            Tenant tenant = new Tenant(
                    tenantId,
                    name,
                    TenantState.PROVISIONING,
                    1,
                    context.epochs().security());
            organization.add(tenant);
            facts.record(command, "TenantProvisioned", TENANT, tenantId, 1, tenantId);
            directory.tenant(tenantId);
            return answer(tenant);
        });
    }

    /** Suspension and the first activation take one person; reactivation and closure take two. */
    public Answer tenantState(Command command, UUID tenantId, TenantState target, Long expectedVersion) {
        platformTenant(command.actor(), tenantId);
        if (target == null) {
            throw invalid("state is required");
        }
        return commands.run(command, tenantId, List.of("tenant.state", tenantId, target, "" + expectedVersion), () -> {
            if (target == TenantState.SUSPENDED) {
                context.waitForProtection();
            }
            Tenant tenant = organization.lockTenant(tenantId, true).orElseThrow(Problem::notFound);
            long epoch = context.epochs().security();
            if (target == TenantState.SUSPENDED) {
                // Protection is never refused for a stale version. Suspending again moves the version too, so that a
                // reactivation requested before cannot be approved after it.
                if (tenant.state() == TenantState.CLOSED) {
                    throw conflict("INVALID_STATE", "A closed tenant cannot be suspended");
                }
                Tenant next = tenant.with(TenantState.SUSPENDED, tenant.confirmedEpoch());
                saveTenant(command, next, "TenantSuspended");
                return answer(next);
            }
            expect(expectedVersion, tenant.version());
            if (target == TenantState.ACTIVE && tenant.state() == TenantState.PROVISIONING) {
                Tenant next = tenant.with(TenantState.ACTIVE, epoch);
                saveTenant(command, next, "TenantActivated");
                return answer(next);
            }
            if (target == TenantState.ACTIVE
                    && (tenant.state() == TenantState.SUSPENDED || tenant.confirmedEpoch() < epoch)
                    && tenant.state() != TenantState.CLOSED) {
                return changes.open(
                        command, ChangeAction.TENANT_REACTIVATION, tenantId, null, "expectedVersion", expectedVersion);
            }
            if (target == TenantState.CLOSED && tenant.state() != TenantState.CLOSED) {
                requireAllBooksClosed(tenantId);
                return changes.open(
                        command, ChangeAction.TENANT_CLOSURE, tenantId, null, "expectedVersion", expectedVersion);
            }
            throw conflict("INVALID_STATE", "The tenant cannot move to this state");
        });
    }

    public Answer createOperator(Command command, UUID tenantId, UUID id, String name) {
        member(command.actor(), "tenancy:org.write", tenantId);
        requireName(name);
        return commands.run(command, tenantId, List.of("operator.create", tenantId, id, name), () -> {
            openTenant(tenantId);
            organization.add(new Operator(tenantId, id, name, PartyState.ACTIVE, 1));
            facts.record(command, "OperatorProvisioned", OPERATOR, id, 1, tenantId);
            directory.operator(tenantId, id);
            return Answer.done("operatorId", id, "state", PartyState.ACTIVE, "version", 1);
        });
    }

    public Answer operatorState(Command command, UUID tenantId, UUID id, PartyState target, Long expectedVersion) {
        member(command.actor(), "tenancy:org.write", tenantId);
        if (target == null) {
            throw invalid("state is required");
        }
        List<Object> fields = List.of("operator.state", tenantId, id, target, "" + expectedVersion);
        return commands.run(command, tenantId, fields, () -> {
            if (target == PartyState.SUSPENDED) {
                context.waitForProtection();
            }
            organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
            Operator operator = organization.lockOperator(tenantId, id, true).orElseThrow(Problem::notFound);
            if (target == PartyState.SUSPENDED && operator.state() != PartyState.CLOSED) {
                Operator next = operator.with(PartyState.SUSPENDED);
                saveOperator(command, next, "OperatorSuspended");
                return answer(next);
            }
            if (target == PartyState.ACTIVE && operator.state() == PartyState.SUSPENDED) {
                expect(expectedVersion, operator.version());
                return changes.open(
                        command,
                        ChangeAction.OPERATOR_REACTIVATION,
                        tenantId,
                        null,
                        "operatorId",
                        id,
                        "expectedVersion",
                        expectedVersion);
            }
            throw conflict("INVALID_STATE", "The operator cannot move to this state");
        });
    }

    public Answer createBook(Command command, UUID tenantId, UUID bookId, String name) {
        member(command.actor(), "tenancy:org.write", tenantId);
        requireName(name);
        return commands.run(command, tenantId, List.of("book.create", tenantId, bookId, name), () -> {
            openTenant(tenantId);
            requireRoom(tenantId);
            long epoch = context.epochs().security();
            organization.add(new Book(tenantId, bookId, name, BookState.DRAFT, 1, null, false, epoch));
            records.addFence(new Records.Fence(tenantId, bookId, epoch, 1, "BLOCKED"));
            facts.record(command, "BookProvisioned", BOOK, bookId, 1, tenantId, "operational", "false");
            directory.book(tenantId, bookId, false);
            return Answer.done("bookId", bookId, "state", BookState.DRAFT, "version", 1);
        });
    }

    public Answer createBrand(Command command, UUID tenantId, UUID bookId, UUID id, String name) {
        command.actor().require("tenancy:org.write");
        command.actor().requireBook(tenantId, bookId);
        requireName(name);
        return commands.run(command, tenantId, List.of("brand.create", tenantId, bookId, id, name), () -> {
            openTenant(tenantId);
            organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
            organization.add(new Brand(tenantId, bookId, id, name, PartyState.ACTIVE, 1));
            facts.record(command, "BrandProvisioned", "BRAND", id, 1, tenantId, "bookId", bookId);
            directory.brand(tenantId, id);
            return Answer.done("brandId", id, "state", PartyState.ACTIVE, "version", 1);
        });
    }

    public Answer createCapitalPool(Command command, UUID tenantId, UUID id, String name) {
        member(command.actor(), "tenancy:org.write", tenantId);
        requireName(name);
        return commands.run(command, tenantId, List.of("pool.create", tenantId, id, name), () -> {
            openTenant(tenantId);
            records.addCapitalPool(tenantId, id, name);
            return Answer.done("capitalPoolId", id);
        });
    }

    /** An attestation recorded by name: S01 cannot verify the configuration of another service. */
    public Answer attestRollout(Command command, UUID tenantId, UUID bookId, String revision, List<String> attested) {
        command.actor().require("tenancy:book.rollout");
        command.actor().requireBook(tenantId, bookId);
        if (revision == null || !revision.matches("[A-Za-z0-9._:-]{1,100}")) {
            throw invalid("configurationRevision is required");
        }
        if (attested == null
                || attested.isEmpty()
                || attested.stream().anyMatch(java.util.Objects::isNull)
                || !workloads.containsAll(attested)) {
            throw invalid("servicesProbed must name serving workloads");
        }
        List<String> sorted = attested.stream().distinct().sorted().toList();
        List<Object> fields = List.of("book.rollout", tenantId, bookId, revision, String.join(",", sorted));
        return commands.run(command, tenantId, fields, () -> {
            organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
            long epoch = context.epochs().security();
            sorted.forEach(workload -> records.attest(
                    tenantId, bookId, workload, revision, command.actor().name(), epoch));
            return Answer.done(
                    "bookId", bookId, "configurationRevision", revision, "servicesProbed", String.join(",", sorted));
        });
    }

    /** One person, at once. Reactivation is an activation, which takes two. */
    public Answer suspendBook(Command command, UUID tenantId, UUID bookId) {
        command.actor().require("tenancy:book.suspend");
        command.actor().requireBook(tenantId, bookId);
        return commands.run(command, tenantId, List.of("book.suspend", tenantId, bookId), () -> {
            context.waitForProtection();
            organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
            Book book = organization.lockBook(tenantId, bookId).orElseThrow(Problem::notFound);
            // Suspending again moves the version, which voids a pending reactivation.
            if (book.state() == BookState.ACTIVE || book.state() == BookState.SUSPENDED) {
                Book next = book.with(BookState.SUSPENDED, book.confirmedEpoch());
                organization.save(next);
                facts.record(command, "BookSuspended", BOOK, bookId, next.version(), tenantId);
                directory.book(tenantId, bookId, true);
                book = next;
            } else {
                throw conflict("INVALID_STATE", "Only an active book can be suspended");
            }
            long publication = records.fence(tenantId, bookId).orElseThrow().version();
            // S14 is not connected in C1: nothing more than the request can be reported (F012-02).
            return Answer.done(
                    "bookId",
                    bookId,
                    "state",
                    book.state(),
                    "version",
                    book.version(),
                    "publicationVersion",
                    publication,
                    "report",
                    "SUSPENSION_REQUESTED",
                    "liveOffers",
                    "UNKNOWN");
        });
    }

    Answer applyTenant(Command command, ChangeRequest change) {
        UUID tenantId = change.tenantId();
        Tenant tenant = organization.lockTenant(tenantId, true).orElseThrow(Problem::notFound);
        expect(change, tenant.version());
        boolean closing = change.action() == ChangeAction.TENANT_CLOSURE;
        if (closing) {
            requireAllBooksClosed(tenantId);
        }
        Tenant next = tenant.with(
                closing ? TenantState.CLOSED : TenantState.ACTIVE,
                context.epochs().security());
        saveTenant(command, next, closing ? "TenantClosed" : "TenantReactivated");
        return answer(next);
    }

    Answer applyOperator(Command command, ChangeRequest change) {
        UUID tenantId = change.tenantId();
        organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
        Operator operator = organization
                .lockOperator(tenantId, UUID.fromString(change.content().get("operatorId")), true)
                .orElseThrow(Problem::notFound);
        expect(change, operator.version());
        Operator next = operator.with(PartyState.ACTIVE);
        saveOperator(command, next, "OperatorReactivated");
        return answer(next);
    }

    private void saveTenant(Command command, Tenant next, String fact) {
        organization.save(next);
        facts.record(command, fact, TENANT, next.id(), next.version(), next.id());
        directory.tenant(next.id());
        directory.books(records.booksOfTenant(next.id()), true);
    }

    private void saveOperator(Command command, Operator next, String fact) {
        organization.save(next);
        facts.record(command, fact, OPERATOR, next.id(), next.version(), next.tenantId());
        directory.operator(next.tenantId(), next.id());
        directory.books(records.booksOfOperator(next.id()), true);
    }

    /** Counted under the head of the directory, so that two creations cannot both take the last place. */
    private void requireRoom(UUID tenantId) {
        directory.lock();
        context.platform();
        Records.BookCounts counts = records.bookCounts(tenantId);
        context.tenant(tenantId);
        if (counts.ofTenant() >= limits.perTenant() || counts.total() >= limits.total()) {
            throw conflict("BOOK_LIMIT", "No further book can be created");
        }
    }

    private void openTenant(UUID tenantId) {
        Tenant tenant = organization.lockTenant(tenantId, false).orElseThrow(Problem::notFound);
        if (tenant.state() == TenantState.CLOSED) {
            throw conflict("INVALID_STATE", "The tenant is closed");
        }
    }

    private void requireAllBooksClosed(UUID tenantId) {
        if (!records.allBooksClosed(tenantId)) {
            throw conflict("BOOKS_OPEN", "A tenant closes after all its books are closed");
        }
    }

    private static final String TENANT = "TENANT";
    private static final String OPERATOR = "OPERATOR";
    private static final String BOOK = "BOOK";

    private static void platformTenant(Principal actor, UUID tenantId) {
        actor.require("tenancy:tenant.write");
        actor.require(Principal.PLATFORM);
        actor.requireTenant(tenantId);
    }

    private static void member(Principal actor, String permission, UUID tenantId) {
        actor.require(permission);
        actor.requireTenant(tenantId);
    }

    private static Answer answer(Tenant tenant) {
        return Answer.done("tenantId", tenant.id(), "state", tenant.state(), "version", tenant.version());
    }

    private static Answer answer(Operator operator) {
        return Answer.done("operatorId", operator.id(), "state", operator.state(), "version", operator.version());
    }

    static void requireName(String name) {
        if (name == null || name.isBlank() || name.length() > 200 || name.indexOf(0) >= 0) {
            throw invalid("A name of at most 200 characters is required");
        }
    }

    static void expect(Long expected, long actual) {
        if (expected == null || expected != actual) {
            throw conflict("STALE_VERSION", "The expected version is not the current one");
        }
    }

    static void expect(ChangeRequest change, long actual) {
        expect(Long.valueOf(change.content().get("expectedVersion")), actual);
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_REQUEST", message);
    }

    private static Problem conflict(String code, String message) {
        return Problem.conflict(code, message);
    }
}
