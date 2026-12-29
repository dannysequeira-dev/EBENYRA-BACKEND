package com.ebenyra.tradingoperations.domain;

import java.util.UUID;

/** The current main line of a family: the market, and the revision that a move has to name. */
public record MainLine(
        UUID profileId, UUID eventId, String familyId, long revision, UUID marketId, UUID instructionId) {}
