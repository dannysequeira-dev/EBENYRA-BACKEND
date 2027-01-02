package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.Holdings;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.ScopeKind;
import com.ebenyra.identity.domain.Target;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** What the edge reads for a screen or for routing. Nothing here permits anything: each command is judged again. */
public class EdgeViews {

    public record HostBook(UUID tenantId, UUID bookId) {}

    /** @param state the usable state of the tenant or book; null for the platform */
    public record Scope(String scopeKind, UUID tenantId, UUID bookId, String state, List<String> permissions) {
        public Scope {
            permissions = List.copyOf(permissions);
        }
    }

    public record Scopes(List<Scope> scopes) {
        public Scopes {
            scopes = List.copyOf(scopes);
        }
    }

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Directory directory;
    private final Authorization authorization;
    private final SessionService sessions;
    private final Access access;
    private final Journal journal;
    private final Clock clock;

    public EdgeViews(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Authorization authorization,
            SessionService sessions,
            Access access,
            Journal journal,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.directory = directory;
        this.authorization = authorization;
        this.sessions = sessions;
        this.access = access;
        this.journal = journal;
        this.clock = clock;
    }

    /** The book of a verified host of a brand; a tenant portal is not resolved here. */
    public HostBook host(String host) {
        epochs.requireOpen();
        if (host == null) {
            throw Problem.notFound();
        }
        return directory
                .resolve(host.toLowerCase(java.util.Locale.ROOT))
                .map(book -> new HostBook(book.tenantId(), book.bookId()))
                .orElseThrow(Problem::notFound);
    }

    /** The tenants and books where the person of a staff session has something to do. */
    public Scopes scopes(String handle) {
        epochs.requireOpen();
        SessionService.View session = sessions.current(handle, null, false);
        if (!Audience.STAFF.name().equals(session.audience())) {
            throw Refusals.session();
        }
        return transaction.snapshot(() -> scopes(session));
    }

    private Scopes scopes(SessionService.View session) {
        Instant now = clock.instant();
        Holdings holdings = authorization.holdings(
                session.subjectId(), now, journal.epochs().security());
        // No staff permission without a second factor.
        if (Assurance.L1.name().equals(session.assurance())
                || authorization.enrolled(session.subjectId()) == Assurance.L1) {
            return new Scopes(List.of());
        }
        Set<String> names = new LinkedHashSet<>();
        holdings.grants().forEach(grant -> names.addAll(grant.usable()));
        Map<String, Permission> catalog = access.catalog(List.copyOf(names));
        List<Scope> found = new ArrayList<>();
        collect(found, holdings, catalog, ScopeKind.PLATFORM, null, null);
        Set<UUID> tenants = new LinkedHashSet<>();
        holdings.grants().stream()
                .map(Grant::tenantId)
                .filter(java.util.Objects::nonNull)
                .forEach(tenants::add);
        for (UUID tenant : tenants) {
            collect(found, holdings, catalog, ScopeKind.TENANT, tenant, null);
            for (UUID book : directory.books(tenant)) {
                collect(found, holdings, catalog, ScopeKind.BOOK, tenant, book);
            }
        }
        return new Scopes(found);
    }

    private void collect(
            List<Scope> found,
            Holdings holdings,
            Map<String, Permission> catalog,
            ScopeKind kind,
            UUID tenant,
            UUID book) {
        var resolved = authorization.resolve(kind, tenant, book);
        if (resolved.isEmpty()) {
            return;
        }
        Target target = resolved.get().target();
        String state = resolved.get().usableState();
        List<String> permitted = catalog.values().stream()
                .filter(permission -> permission.audiences().contains(Audience.STAFF.name())
                        && permission.scopeKinds().contains(kind)
                        && (state == null || permission.states().contains(state))
                        && holdings.of(permission, target) == Holdings.Holding.HELD)
                .map(Permission::name)
                .sorted()
                .toList();
        if (!permitted.isEmpty()) {
            found.add(new Scope(kind.name(), tenant, book, state, permitted));
        }
    }
}
