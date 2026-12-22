package com.ebenyra.transactions.domain.service.dto.response;

/**
 * @param status the reported status of the quarantine after the call
 * @param recorded false when the lift was already recorded
 */
public record LiftReport(String findingId, String status, boolean recorded, boolean applicationStated) {}
