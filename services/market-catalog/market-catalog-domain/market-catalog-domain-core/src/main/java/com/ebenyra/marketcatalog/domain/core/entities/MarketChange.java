package com.ebenyra.marketcatalog.domain.core.entities;

import com.ebenyra.marketcatalog.domain.core.valueobjects.MarketState;
import java.time.Instant;

/** One revision of a market: what it became, who made it so, why and when. */
public record MarketChange(
        int revision, MarketState state, String actor, String reason, Instant recordedAt, int selections) {}
