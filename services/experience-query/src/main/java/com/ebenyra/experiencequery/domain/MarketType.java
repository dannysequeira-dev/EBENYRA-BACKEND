package com.ebenyra.experiencequery.domain;

import java.util.UUID;

/** What the market owner defines an offered market as, as the publication owner states it. */
public record MarketType(UUID templateId, int templateRevision, String periodCode) {}
