package com.ebenyra.transactions.domain.service.ports.input.service;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import com.ebenyra.transactions.domain.service.dto.response.LiftReport;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineStatus;
import java.util.Optional;
import java.util.UUID;

/** The governed lift of a quarantine (ADR-021). */
public interface QuarantineLiftService {

    /**
     * The status of a quarantine as this service reports it; a lift changes this and nothing the guard reads.
     *
     * <p>The quarantine row carries no scope, so the scope is taken from what is authoritative: the recorded lift if there is
     * one, otherwise the scope of the operation that the quarantine expects. A caller that asks for another scope than that
     * gets nothing, as for a quarantine that does not exist. When no scope can be established (the expected operation is
     * not in this database, as for an operation that a restore made Transactions forget), nobody reads the status through
     * this call: a credential that covers every scope cannot hold the read permission (the platform refuses it), and an
     * identifier is never an authorization. The control plane and the database hold the record in that case.
     *
     * @param scope the scope that the credential of the caller covers and that it asks about
     */
    Optional<QuarantineStatus> status(String findingId, Scope scope);

    /**
     * @param scope the scope of the quarantine, which the credential of the caller must cover
     */
    LiftReport lift(UUID incidentId, String findingId, Scope scope, LiftProof proof);
}
