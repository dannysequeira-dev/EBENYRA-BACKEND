package com.ebenyra.tenancypolicy.application.port;

import com.ebenyra.tenancypolicy.domain.BookState;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.Principal;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** The facts of the organization that are intervals, lists, fences and two-person changes. */
public interface Records {

    record Owned(UUID tenantId, UUID id) {}

    record Fence(UUID tenantId, UUID bookId, long epoch, long version, String state) {}

    /** All that the directory record and the fence of a book are made of, as one row. */
    record BookView(
            UUID tenantId,
            UUID bookId,
            BookState state,
            long version,
            long confirmedEpoch,
            UUID realmId,
            TenantState tenantState,
            long tenantConfirmedEpoch,
            UUID operatorId,
            PartyState operatorState,
            String jurisdiction,
            long fenceVersion,
            String fenceState,
            Map<String, Boolean> products) {
        public BookView {
            products = Map.copyOf(products);
        }
    }

    /** How many books there are, of one tenant and in total. */
    record BookCounts(long ofTenant, long total) {}

    /** The views of the books, in one read, in the order of their identifiers. */
    List<BookView> bookViews(List<UUID> bookIds, Instant at);

    /** Counts every tenant's books: call it in platform mode, under the lock of the directory head. */
    BookCounts bookCounts(UUID tenantId);

    Optional<UUID> operatorAt(UUID bookId, Instant at);

    /** Closes the open assignment and opens the next one. */
    void assignOperator(UUID tenantId, UUID bookId, UUID operatorId, Instant at, String actor);

    Optional<String> jurisdictionAt(UUID bookId, Instant at);

    void bindJurisdiction(UUID tenantId, UUID bookId, String jurisdiction, Instant at, String actor);

    Optional<UUID> realm(UUID tenantId);

    void addRealm(UUID tenantId, UUID realmId);

    /** Product name to whether the book declares it. */
    Map<String, Boolean> products(UUID bookId);

    void declareProducts(UUID tenantId, UUID bookId, Map<String, Boolean> products);

    void attest(UUID tenantId, UUID bookId, String workload, String revision, String actor, long epoch);

    Set<String> attested(UUID bookId, long epoch);

    void addCapitalPool(UUID tenantId, UUID id, String name);

    List<UUID> tenants();

    List<Owned> operators();

    List<Owned> brands();

    List<Owned> domains();

    List<Owned> books();

    List<Owned> booksOfTenant(UUID tenantId);

    List<Owned> booksOfOperator(UUID operatorId);

    List<Owned> booksOfJurisdiction(String jurisdiction);

    boolean allBooksClosed(UUID tenantId);

    Optional<Fence> fence(UUID tenantId, UUID bookId);

    void addFence(Fence fence);

    void moveFences(List<Fence> fences);

    /**
     * Whether another binding holds the host against this tenant: a verified one of another tenant, one of another
     * tenant that was verified and released after {@code cooledAfter}, or, for a new claim, any live one of this
     * tenant.
     */
    boolean hostHeld(String host, UUID tenantId, Instant cooledAfter, boolean claiming);

    /**
     * Bindings to look at again: verified or failing ones checked before the instant or waiting for a second answer,
     * and unverified claims made before {@code claimedBefore}, which expire.
     */
    List<Owned> domainsDue(Instant checkedBefore, Instant claimedBefore, int limit);

    /** Whether the binding is an unverified claim made before the instant. */
    boolean claimExpired(UUID bindingId, Instant claimedBefore);

    long failingDomains();

    void add(ChangeRequest request, String reason, Principal.Origin origin);

    Optional<ChangeRequest> change(UUID id);

    Optional<ChangeRequest> lockChange(UUID id);

    /** @param requesterDecision the standing-authority decision that the execution relied on, or null */
    void decide(ChangeRequest request, boolean approve, Principal approver, String reason, UUID requesterDecision);
}
