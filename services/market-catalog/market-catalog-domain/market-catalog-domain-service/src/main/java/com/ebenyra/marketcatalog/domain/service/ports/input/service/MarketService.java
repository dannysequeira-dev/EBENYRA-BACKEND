package com.ebenyra.marketcatalog.domain.service.ports.input.service;

import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.CreateMarket;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketHistory;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import java.util.List;
import java.util.UUID;

public interface MarketService {

    MarketView create(CommandContext context, CreateMarket command);

    MarketView select(
            CommandContext context, UUID marketId, Integer expectedRevision, List<CreateMarket.Selection> selections);

    MarketView define(CommandContext context, UUID marketId, Integer expectedRevision);

    MarketView archive(CommandContext context, UUID marketId, Integer expectedRevision);

    MarketView get(UUID tenantId, UUID marketId);

    Page<MarketView> byEvent(UUID tenantId, UUID eventId, UUID after, int limit);

    /** Every revision above the given one, oldest first, with who made it and why. */
    MarketHistory history(UUID tenantId, UUID marketId, int after, int limit);
}
