package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.response.ReassertionReport;
import java.util.UUID;

/** Sends the steps that Transactions recorded once more to an owner that may have lost them in a restore. */
public interface ReassertionService {

    /**
     * @param scope the one scope to reassert, or null for every scope of the deployment
     */
    ReassertionReport reassert(UUID incidentId, Scope scope);
}
