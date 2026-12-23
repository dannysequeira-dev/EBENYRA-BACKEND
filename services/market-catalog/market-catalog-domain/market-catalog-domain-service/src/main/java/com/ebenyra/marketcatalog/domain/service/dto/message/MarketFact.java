package com.ebenyra.marketcatalog.domain.service.dto.message;

import java.time.Instant;
import java.util.UUID;

/** A durable fact. The subject tells apart facts of one type at one version, such as the selections of a market. */
public record MarketFact(
        String type,
        UUID tenantId,
        String aggregateType,
        UUID aggregateId,
        long aggregateVersion,
        String subject,
        UUID eventId,
        UUID marketTypeId,
        String periodCode,
        String specifierKey,
        Integer templateRevision,
        Boolean archived,
        String actor,
        String causationId,
        Instant occurredAt) {}
