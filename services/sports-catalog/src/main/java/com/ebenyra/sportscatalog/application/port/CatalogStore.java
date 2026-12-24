package com.ebenyra.sportscatalog.application.port;

import com.ebenyra.sportscatalog.domain.CatalogEntry;
import com.ebenyra.sportscatalog.domain.CatalogKind;
import com.ebenyra.sportscatalog.domain.CatalogRevision;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The catalog of one tenant at a time. Entries of another tenant do not exist for the caller. */
public interface CatalogStore {

    /** Refuses a second entry with the same code under the same parent. */
    void create(CatalogEntry entry, CatalogRevision first, String actor, String reason);

    /** The entry, locked against concurrent changes until the transaction ends. */
    Optional<CatalogEntry> lock(UUID tenantId, UUID id);

    /** The entry, locked against changes while others may take the same lock. */
    Optional<CatalogEntry> lockShared(UUID tenantId, UUID id);

    Optional<CatalogEntry> find(UUID tenantId, UUID id);

    Optional<CatalogRevision> revision(UUID id, int revision);

    void saveRevision(CatalogEntry entry, CatalogRevision next, String actor, String reason);

    void activate(CatalogEntry entry, int revision, String actor, String reason);

    void archive(CatalogEntry entry, String actor, String reason);

    /** Entries of one kind, ordered by code and identity, after the given entry. */
    List<CatalogEntry> list(UUID tenantId, CatalogKind kind, UUID parentId, UUID after, int limit);
}
