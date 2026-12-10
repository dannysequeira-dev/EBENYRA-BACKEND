package com.ebenyra.recoverycontrol.domain;

/**
 * The technical limits on the evidence of one incident, so that no incident can grow without bound (N4). They are
 * limits of the control plane, not business rules: the values are placeholders that need an owner decision, and the
 * database enforces the same limits again in a trigger (migration V7).
 *
 * @param maxRunsPerScope the run statements kept for one scope of one incident, superseded runs included
 * @param maxBytesPerIncident the bytes of every statement kept for one incident
 * @param maxFindingsPerIncident the findings stated by every kept run of one incident, a finding that several runs
 *     state counted once for each
 */
public record EvidenceLimits(long maxRunsPerScope, long maxBytesPerIncident, long maxFindingsPerIncident) {

    public static final long DEFAULT_RUNS_PER_SCOPE = 20;
    public static final long DEFAULT_BYTES_PER_INCIDENT = 64L * 1024 * 1024;
    public static final long DEFAULT_FINDINGS_PER_INCIDENT = 200_000;

    /**
     * The hard ceilings: no configuration may state a limit above them, so that a value cannot effectively switch the
     * protection off. The database holds the same numbers in the CHECK constraints of {@code recovery_limits}
     * (migration V12), and a test compares them.
     */
    public static final long CEILING_RUNS_PER_SCOPE = 100;

    public static final long CEILING_BYTES_PER_INCIDENT = 256L * 1024 * 1024;
    public static final long CEILING_FINDINGS_PER_INCIDENT = 1_000_000;

    /** The bytes of one statement. Fixed: it is also the limit that the parser and the database apply. */
    public static final int MAX_STATEMENT_BYTES = 1_048_576;

    /**
     * The operations that one pass names, and the pending operations that one run reads. A technical bound of the
     * control plane that needs an owner decision: each operation of a pass is a statement of its own, so the bytes of
     * the incident bound the total as well.
     */
    public static final int MAX_OPERATIONS = 100_000;

    public EvidenceLimits {
        if (maxRunsPerScope < 1 || maxBytesPerIncident < MAX_STATEMENT_BYTES || maxFindingsPerIncident < 1) {
            throw new IllegalArgumentException(
                    "A limit is positive, and an incident holds at least one statement of the largest size");
        }
        if (maxRunsPerScope > CEILING_RUNS_PER_SCOPE
                || maxBytesPerIncident > CEILING_BYTES_PER_INCIDENT
                || maxFindingsPerIncident > CEILING_FINDINGS_PER_INCIDENT) {
            throw new IllegalArgumentException("A limit is at most " + CEILING_RUNS_PER_SCOPE + " runs per scope, "
                    + CEILING_BYTES_PER_INCIDENT + " bytes and " + CEILING_FINDINGS_PER_INCIDENT
                    + " findings per incident");
        }
    }

    public static EvidenceLimits defaults() {
        return new EvidenceLimits(DEFAULT_RUNS_PER_SCOPE, DEFAULT_BYTES_PER_INCIDENT, DEFAULT_FINDINGS_PER_INCIDENT);
    }
}
