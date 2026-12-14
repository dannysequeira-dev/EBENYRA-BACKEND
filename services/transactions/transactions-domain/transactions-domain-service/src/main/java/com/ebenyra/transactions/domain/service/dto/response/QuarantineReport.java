package com.ebenyra.transactions.domain.service.dto.response;

/**
 * @param evidenceKept every statement was kept by the control plane
 */
public record QuarantineReport(int quarantined, boolean evidenceKept) {}
