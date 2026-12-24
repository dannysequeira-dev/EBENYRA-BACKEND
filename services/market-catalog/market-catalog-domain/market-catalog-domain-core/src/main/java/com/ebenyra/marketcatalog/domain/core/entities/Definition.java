package com.ebenyra.marketcatalog.domain.core.entities;

import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import java.util.UUID;

/** The identity of a market type or template and which of its revisions is usable. */
public record Definition(
        UUID id,
        UUID tenantId,
        DefinitionKind kind,
        String code,
        int latestRevision,
        int activeRevision,
        long version,
        boolean archived) {

    public Definition drafted() {
        return new Definition(id, tenantId, kind, code, latestRevision + 1, activeRevision, version + 1, false);
    }

    public Definition activated(int revision) {
        return new Definition(id, tenantId, kind, code, revision, revision, version + 1, false);
    }

    public Definition retired() {
        return new Definition(id, tenantId, kind, code, latestRevision, activeRevision, version + 1, true);
    }

    /** Whether the revision is the one that something new may be built on. */
    public boolean usable(int revision) {
        return !archived && activeRevision == revision;
    }
}
