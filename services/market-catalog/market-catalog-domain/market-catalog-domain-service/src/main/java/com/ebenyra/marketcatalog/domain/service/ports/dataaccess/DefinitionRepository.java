package com.ebenyra.marketcatalog.domain.service.ports.dataaccess;

import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The market types and templates of one tenant at a time. */
public interface DefinitionRepository {

    /** Refuses a second definition of the same kind with the same code. */
    void create(Definition definition, DefinitionRevision first, String actor, String reason);

    Optional<Definition> lock(UUID tenantId, UUID id);

    /** Locked against changes while others may take the same lock. */
    Optional<Definition> lockShared(UUID tenantId, UUID id);

    Optional<Definition> find(UUID tenantId, UUID id);

    Optional<DefinitionRevision> revision(UUID id, int revision);

    void saveRevision(Definition definition, DefinitionRevision next, String actor, String reason);

    void activate(Definition definition, int revision, String actor, String reason);

    void archive(Definition definition, String actor, String reason);

    /** Usable templates of a sport, and of a period when one is named, after the given identity. */
    List<Definition> templates(UUID tenantId, UUID sportId, String periodCode, UUID after, int limit);

    /** Every definition of a kind, drafts and archived ones included, after the given identity. */
    List<Definition> list(UUID tenantId, DefinitionKind kind, UUID after, int limit);
}
