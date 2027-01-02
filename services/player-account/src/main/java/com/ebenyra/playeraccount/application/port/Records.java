package com.ebenyra.playeraccount.application.port;

import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Restriction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Everything beside the account: restrictions, history, cases, changes and sealed values. */
public interface Records {

    /** Locks the row of the identity in the realm, creating it first. */
    void guard(UUID tenantId, UUID realmId, UUID subjectId);

    /** The next number of the block of this epoch; empty when the block is full. */
    Optional<Long> nextNumber(UUID tenantId, UUID bookId, long epoch, long start, long block);

    void status(Account account, String cause, String actor, Instant at);

    List<Map<String, Object>> history(UUID tenantId, UUID accountId);

    void acceptTerms(Account account, String version, Instant at);

    void restrict(Restriction restriction);

    /** Every restriction of the account, lifted ones included. */
    List<Restriction> restrictions(UUID tenantId, UUID accountId);

    void lift(UUID tenantId, UUID restrictionId, String requester, String approver, Instant at);

    /** Whether the identity has a case, a request or an open protective restriction in this realm. */
    boolean protectedIdentity(UUID tenantId, UUID realmId, UUID subjectId);

    /** Whether the identity has a case or a request. */
    boolean protectionAsked(UUID tenantId, UUID realmId, UUID subjectId);

    void closureRequested(Account account, String reasonCode, Instant at);

    boolean closureAsked(UUID tenantId, UUID accountId);

    record Request(UUID id, UUID bookId, UUID accountId, Instant requestedAt) {}

    void protectiveRequest(UUID id, Account account, Instant at);

    /** Requests for which no officer opened a case yet. */
    List<Request> openRequests(UUID tenantId);

    long openRequestCount();

    record Case(UUID id, UUID tenantId, UUID realmId, UUID subjectId, String reasonCode, Instant openedAt) {}

    record CaseAccount(UUID accountId, UUID bookId, String state, String failure) {}

    void openCase(Case opened, String officer);

    /** Gives the open requests of the identity the case. */
    void attach(UUID tenantId, UUID realmId, UUID subjectId, UUID caseId);

    Optional<Case> protectiveCase(UUID tenantId, UUID caseId);

    List<Case> casesOf(UUID tenantId, UUID realmId, UUID subjectId);

    void caseAccount(UUID caseId, Account account, String state, String failure, Instant at);

    List<CaseAccount> caseAccounts(UUID tenantId, UUID caseId);

    /** Sealed identifying values; the category names the table: profile, contact or external. */
    record Sealed(String name, int keyVersion, byte[] bytes) {
        public Sealed {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    void seal(Account account, Sealed value, Instant at);

    List<Sealed> sealed(UUID tenantId, UUID accountId);

    long reveals(UUID tenantId, String actor, Instant since);

    void revealed(Account account, String field, String actor, String reason, Instant at);

    Optional<String> agent(UUID tenantId, UUID accountId);

    void assignAgent(Account account, String agentRef, Instant at);

    record Change(
            UUID id,
            UUID tenantId,
            UUID bookId,
            String action,
            UUID accountId,
            Map<String, String> content,
            String digest,
            String requester,
            String state,
            long epoch,
            Instant expiresAt) {
        public Change {
            content = Map.copyOf(content);
        }
    }

    void request(Change change, Instant now);

    Optional<Change> change(UUID tenantId, UUID changeId);

    Optional<Change> lockChange(UUID tenantId, UUID changeId);

    void decide(Change change, boolean approved, String approver, String reason, UUID requesterDecision, Instant at);

    void release(UUID tenantId, UUID bookId, long epoch, String requester, String approver, Instant at);

    boolean released(UUID tenantId, UUID bookId, long epoch);
}
