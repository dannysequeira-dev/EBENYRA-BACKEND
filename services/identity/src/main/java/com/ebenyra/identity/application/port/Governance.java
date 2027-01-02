package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Restriction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** What the commands of administration write and lock. A null tenant is the platform. */
public interface Governance {

    /** The latest version of a role; {@code tenantId} is null for a template and for a role of the platform. */
    record Role(
            UUID id,
            int version,
            UUID tenantId,
            String name,
            boolean independent,
            boolean system,
            Set<Grant.Scope> scopes,
            Set<String> usable,
            Set<String> delegable,
            boolean withdrawn) {
        public Role {
            scopes = Set.copyOf(scopes);
            usable = Set.copyOf(usable);
            delegable = Set.copyOf(delegable);
        }
    }

    record Held(UUID id, UUID subjectId, UUID tenantId, UUID roleId, Grant grant) {}

    record Restricted(UUID id, UUID subjectId, UUID tenantId, Restriction.Kind kind, UUID bookId, boolean lifted) {}

    /** @param tenantId null for a change of the platform */
    record Change(
            UUID id,
            String kind,
            UUID tenantId,
            UUID requester,
            Map<String, String> payload,
            String state,
            Instant createdAt,
            Instant expiresAt,
            long epoch) {
        public Change {
            payload = Map.copyOf(payload);
        }
    }

    record RecoveryKey(
            UUID tenantId, int version, String publicKey, String fingerprint, String holderOne, String holderTwo) {}

    record Marked(UUID tenantId, Instant markedAt) {}

    /** Locks the head of the authority of a tenant, creating it on first use, until the transaction ends. */
    void lockTenant(UUID tenantId);

    void raiseVersion(UUID tenantId);

    boolean marked(UUID tenantId);

    void mark(UUID tenantId, Instant now);

    /** The tenants where the subject has a grant or restriction that still exists. */
    List<UUID> tenantsOf(UUID subjectId);

    /** The subjects with a grant that is not revoked in the tenant. */
    List<UUID> holders(UUID tenantId);

    Optional<Role> role(UUID roleId);

    /** The role at the version that this grant holds. */
    Optional<Role> roleOfGrant(UUID grantId);

    /** The templates and the roles of the tenant. */
    List<Role> roles(UUID tenantId);

    /** A new role, or its next version. */
    void saveRole(Role role, Instant now);

    /** Every version: all grants of the role stop. */
    void withdraw(UUID roleId, Instant now);

    /** The grants that are neither revoked nor of a withdrawn version. */
    List<Held> grantsOf(UUID tenantId);

    Optional<Held> grant(UUID grantId);

    List<Held> grantsOfSubject(UUID subjectId);

    void giveGrant(
            UUID subjectId,
            UUID tenantId,
            GrantSpec spec,
            int roleVersion,
            long epoch,
            UUID requestedBy,
            UUID approvedBy,
            Instant now);

    void revoke(UUID grantId, Instant now);

    /** After a replacement of methods: every grant waits for its tenant. */
    void unconfirm(UUID subjectId);

    void confirm(UUID grantId, long epoch);

    List<Restricted> restrictionsOf(UUID subjectId);

    Optional<Restricted> restriction(UUID restrictionId);

    void restrict(Restricted restriction, UUID placedBy, Instant now);

    void lift(UUID restrictionId, Instant now);

    /** The distinct persons that this one restricted since. */
    Set<UUID> restrictedBy(UUID actorId, Instant since);

    /** @param action LOCK or DISABLE */
    Set<UUID> containedBy(UUID actorId, String action, Instant since);

    void contained(UUID actorId, UUID subjectId, String action, Instant now);

    void create(Change change);

    /** Locked until the transaction ends. */
    Optional<Change> lockChange(UUID changeId);

    void decide(UUID changeId, String state, UUID decidedBy, Instant now);

    List<Change> pending(UUID tenantId);

    /** Who asked for and who decided the applied changes of this kind about this subject. */
    Set<UUID> peopleOfApplied(String kind, UUID subjectId);

    Optional<RecoveryKey> recoveryKey(UUID tenantId);

    /** The newest key that S01 had seen before a restore. */
    record WitnessedKey(int version, String fingerprint) {}

    Optional<WitnessedKey> witnessedKey(UUID tenantId);

    /** Kept only when newer than what is held. */
    void witnessKey(UUID tenantId, int version, String fingerprint);

    /** Locks and disablings by people of staff since then. */
    int containmentsSince(Instant since);

    /** Uses of statements of tenant recovery authorities since then. */
    int tenantStatementsSince(Instant since);

    void storeKey(RecoveryKey key, UUID registeredBy, UUID approvedBy, Instant now);

    /** False when the statement was used before. */
    boolean useStatement(UUID statementId, UUID tenantId, String purpose, Instant now);

    List<RecoveryKey> recoveryKeys();

    List<Marked> marks();
}
