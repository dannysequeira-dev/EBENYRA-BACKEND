package com.ebenyra.marketcatalog.domain.service.dto.response;

import com.ebenyra.marketcatalog.domain.service.dto.command.DefinitionContent;
import java.util.UUID;

public record DefinitionView(
        UUID id,
        UUID tenantId,
        String kind,
        String code,
        int latestRevision,
        int activeRevision,
        boolean archived,
        int revision,
        String state,
        String name,
        DefinitionContent content) {}
