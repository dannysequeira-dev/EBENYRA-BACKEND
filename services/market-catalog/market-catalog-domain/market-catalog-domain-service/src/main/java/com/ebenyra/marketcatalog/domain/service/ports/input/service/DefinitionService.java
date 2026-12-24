package com.ebenyra.marketcatalog.domain.service.ports.input.service;

import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.DefinitionContent;
import com.ebenyra.marketcatalog.domain.service.dto.response.DefinitionView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import java.util.UUID;

/** Market types and templates: kind is MARKET_TYPE or TEMPLATE. */
public interface DefinitionService {

    DefinitionView create(CommandContext context, String kind, String code, String name, DefinitionContent content);

    DefinitionView revise(
            CommandContext context,
            String kind,
            UUID id,
            Integer expectedRevision,
            String name,
            DefinitionContent content);

    DefinitionView activate(CommandContext context, String kind, UUID id, int revision);

    DefinitionView archive(CommandContext context, String kind, UUID id, Integer expectedRevision);

    DefinitionView get(UUID tenantId, String kind, UUID id, Integer revision);

    Page<DefinitionView> templates(UUID tenantId, UUID sportId, String periodCode, UUID after, int limit);

    /** Every definition of a kind at its newest revision, whatever its state. */
    Page<DefinitionView> list(UUID tenantId, String kind, UUID after, int limit);
}
