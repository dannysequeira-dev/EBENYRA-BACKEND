package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.command.QuarantineFinding;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineReport;
import java.util.List;
import java.util.UUID;

/** Isolates what a recovery found lost or ambiguous. */
public interface QuarantineService {

    /**
     * Each quarantine is first stated to the control plane, which keeps it only if it equals the proposal that
     * a recovery run stated for its finding, in the scope of that run. Only a quarantine that the control plane kept
     * is applied here, so a caller cannot isolate a stake or an operation with values that no run derived. Nothing is
     * applied for a quarantine that was not kept. Once it is applied (or was already), this service states that to the
     * control plane, which does not count a kept quarantine as resolving anything without that statement.
     *
     * <p>An interruption between the steps is repaired only by calling again with the same entries: nothing forces
     * the call and nothing detects that it was not made, except that the incident then never becomes eligible.
     *
     * @param scope the scope of the findings, which the caller's credential must cover
     */
    QuarantineReport quarantine(UUID incidentId, Scope scope, List<QuarantineFinding> entries);
}
