package com.ebenyra.transactions.domain.service.dto.response;

/**
 * @param passes the passes that this call made
 * @param retrying the steps of the last pass that are still to be retried
 * @param evidenceKept every statement was kept by the control plane
 * @param settled the last pass applied nothing new, moved no operation, has nothing to retry, and examined every
 *     operation that it began with
 * @param inventoryCount the operations without a final outcome at the start of the last pass
 * @param examined how many of them the last pass examined
 * @param unfinishedAfter how many operations still have no final outcome after the last pass
 */
public record ReassertionReport(
        int passes,
        long applied,
        long retrying,
        int escalations,
        boolean settled,
        boolean evidenceKept,
        int inventoryCount,
        int examined,
        long unfinishedAfter) {}
