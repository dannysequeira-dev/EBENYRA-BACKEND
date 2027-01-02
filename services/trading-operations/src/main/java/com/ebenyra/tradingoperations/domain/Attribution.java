package com.ebenyra.tradingoperations.domain;

import java.util.UUID;

/**
 * The person behind a change, as the delegated context stated it. It is stored beside the workload that acted and is
 * never part of the stored content, which an earlier image has to read. No rule of the domain judges by it.
 *
 * @param subject the tenant-scoped actor reference
 */
public record Attribution(String kind, String subject, UUID decisionId, long grantVersion) {}
