package com.ebenyra.reconciliation.application.port;

/**
 * Whether routine work may start: this service holds a valid recovery lease of an open (or legacy) phase. It is a cheap
 * question that saves a sweep from starting while a recovery is in progress. It decides nothing about a write: every
 * write of a run is admitted by the fence and by the database, as always.
 */
public interface SweepAdmission {

    boolean open();
}
