package com.ebenyra.experiencequery.domain;

import java.util.UUID;

/** What the owners define an offered market as, as the publication owner states it. */
public record MarketType(UUID sportId, UUID templateId, int templateRevision, String periodCode) {}
