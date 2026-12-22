package com.ebenyra.common.application.ports;

/**
 * What an admission was granted under: the epoch, the incident and the phase of the very lease and gate row that the
 * check used. A use case that must act for one recovery compares its authorization with this value, which cannot
 * differ from what the database was told, and never with a separate read of the monitor.
 *
 * @param epoch the epoch of the verified lease
 * @param incident the incident that the lease names, as the control plane signed it, or {@code -} when there is none
 * @param phase the phase of the lease
 */
public record AdmittedContext(long epoch, String incident, String phase) {}
