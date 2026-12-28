package com.ebenyra.websocketgateway.domain;

/**
 * An entry of the staff ticker as S35 wrote it, with what a subscription filters by.
 *
 * @param json the whole entry, passed on unchanged
 */
public record TickerEntry(String eventId, String marketId, String profileId, String json) {}
