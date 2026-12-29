package com.ebenyra.tradingoperations.domain;

import java.util.UUID;

/** A trader's hold on a market of a profile. Each change has the next version, so that an older one cannot win. */
public record Suspension(UUID profileId, UUID marketId, long version, boolean suspended) {}
