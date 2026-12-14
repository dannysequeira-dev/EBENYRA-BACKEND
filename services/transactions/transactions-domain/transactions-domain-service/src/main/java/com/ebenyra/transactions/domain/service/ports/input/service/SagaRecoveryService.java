package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.transactions.domain.service.dto.response.BacklogView;

/** Resumes operations whose lease expired, whether after an unknown outcome or a crash. */
public interface SagaRecoveryService {

    /**
     * Claims due operations. A claim is new work, so it is admitted as regular work: while the service
     * is fenced it is refused and the worker waits for the next cycle.
     */
    void recoverDue();

    BacklogView backlog();
}
