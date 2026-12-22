package com.ebenyra.transactions.dataaccess.quarantine.entities;

import java.util.UUID;

/** A {@code quarantine_lift} row, without the instant at which the database recorded it. */
public record QuarantineLiftRow(
        String findingId,
        UUID liftIncidentId,
        long liftEpoch,
        String disposition,
        String scope,
        String liftRequestDigest,
        String authorizationDigest,
        String approvalsDigest,
        String technicalDigest,
        String financialDigest,
        String basisRunDigest,
        long basisRunSequence,
        long trustVersion) {}
