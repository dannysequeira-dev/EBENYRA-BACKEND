package com.ebenyra.tradingoperations.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * What of the instruction history is asked for. Every part is optional except that a market or a start bounds the
 * search.
 *
 * @param from received at or after
 * @param until received before
 * @param after the last instruction of the page before
 */
public record HistoryQuery(
        UUID marketId, UUID eventId, UUID profileId, String source, Instant from, Instant until, UUID after) {}
