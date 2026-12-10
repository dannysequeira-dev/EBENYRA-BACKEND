package com.ebenyra.recoverycontrol.application;

/**
 * A recorded revocation and what it did at once.
 *
 * @param initiatedIncident the incident that it started, or null
 */
public record RevocationReceipt(
        String keyId, int keyVersion, String reason, int voidedApprovals, String initiatedIncident) {}
