package com.ebenyra.marketcatalog.domain.service.policies;

public final class MarketPermissions {

    public static final String READ = "markets:read";
    /** Creating a market from definitions that stand, and nothing else. */
    public static final String CREATE = "markets:create";

    public static final String WRITE = "markets:write";

    private MarketPermissions() {}
}
