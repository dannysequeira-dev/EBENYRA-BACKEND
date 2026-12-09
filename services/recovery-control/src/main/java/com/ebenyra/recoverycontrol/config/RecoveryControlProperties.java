package com.ebenyra.recoverycontrol.config;

import com.ebenyra.recoverycontrol.domain.EvidenceLimits;
import com.ebenyra.recoverycontrol.domain.TicketLimits;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Which environment and deployment this control plane serves, which roots it accepts and how it
 * leases.
 *
 * <p>Only {@code sandbox} starts. No production custody of keys has been selected or built, and this
 * refusal keeps the control plane out of any other environment until it is.
 *
 * @param technicalRootFingerprints SHA-256 of each accepted 32 byte root key; more than one only
 *     while a root is rotated
 * @param stateKeyFile sandbox only: the PKCS#8 file of the state key; empty means no lease is given
 * @param leaseTtl how long a service may rely on a lease, from the moment it asked
 * @param transactionTimeout the longest database transaction that the services allow
 * @param evidence the limits on the evidence of one incident; absent values take the defaults of
 *     {@link EvidenceLimits}
 * @param tickets the bounds on the run tickets of one scope; absent values take the defaults of {@link TicketLimits}
 */
@ConfigurationProperties("ebenyra.recovery-control")
public record RecoveryControlProperties(
        String environment,
        String deployment,
        List<String> technicalRootFingerprints,
        List<String> financialRootFingerprints,
        String stateKeyFile,
        Duration leaseTtl,
        Duration transactionTimeout,
        Evidence evidence,
        Tickets tickets) {

    /**
     * Technical limits. The defaults are provisional values that the owner approved; the owner still decides the values
     * before any real use (N4). A value that is not positive or is above the hard ceiling of {@link EvidenceLimits}
     * stops the start.
     *
     * @param maxRunsPerScope the run statements kept for one scope of one incident
     * @param maxBytesPerIncident the bytes of every statement kept for one incident
     * @param maxFindingsPerIncident the findings that the kept runs of one incident state
     */
    public record Evidence(Long maxRunsPerScope, Long maxBytesPerIncident, Long maxFindingsPerIncident) {

        long runs() {
            return maxRunsPerScope == null ? EvidenceLimits.DEFAULT_RUNS_PER_SCOPE : maxRunsPerScope;
        }

        long bytes() {
            return maxBytesPerIncident == null ? EvidenceLimits.DEFAULT_BYTES_PER_INCIDENT : maxBytesPerIncident;
        }

        long findings() {
            return maxFindingsPerIncident == null
                    ? EvidenceLimits.DEFAULT_FINDINGS_PER_INCIDENT
                    : maxFindingsPerIncident;
        }

        EvidenceLimits limits() {
            return new EvidenceLimits(runs(), bytes(), findings());
        }
    }

    /**
     * @param maxOutstandingPerScope the tickets above the newest kept run of one scope of one incident
     * @param maxPerScope the tickets that one scope of one incident ever takes
     */
    public record Tickets(Long maxOutstandingPerScope, Long maxPerScope) {

        long outstanding() {
            return maxOutstandingPerScope == null ? TicketLimits.DEFAULT_OUTSTANDING_PER_SCOPE : maxOutstandingPerScope;
        }

        long total() {
            return maxPerScope == null ? TicketLimits.DEFAULT_PER_SCOPE : maxPerScope;
        }

        TicketLimits limits() {
            return new TicketLimits(outstanding(), total());
        }
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._:+-]{1,128}");

    public RecoveryControlProperties {
        if (!"sandbox".equals(environment)) {
            throw new IllegalStateException("Only the sandbox environment may start: no production key custody exists");
        }
        if (deployment == null || !NAME.matcher(deployment).matches()) {
            throw new IllegalStateException("A deployment name is required");
        }
        technicalRootFingerprints =
                technicalRootFingerprints == null ? List.of() : List.copyOf(technicalRootFingerprints);
        financialRootFingerprints =
                financialRootFingerprints == null ? List.of() : List.copyOf(financialRootFingerprints);
        evidence = evidence == null ? new Evidence(null, null, null) : evidence;
        tickets = tickets == null ? new Tickets(null, null) : tickets;
        // A limit that is not positive, or above its hard ceiling, or that the database or the parser cannot honour,
        // stops the start, not the first submission.
        evidence.limits();
        tickets.limits();
    }

    public EvidenceLimits evidenceLimits() {
        return evidence.limits();
    }

    public TicketLimits ticketLimits() {
        return tickets.limits();
    }

    /**
     * What the migrations write into {@code recovery_limits}: the validated numbers, as plain integers, so that the
     * database holds exactly the limits that the application applies.
     */
    public Map<String, String> migrationPlaceholders() {
        // Read from the resolved values of this configuration, which the constructor validated: the composition root
        // calls nothing of the domain, it only hands the numbers on.
        return Map.of(
                "evidenceMaxRunsPerScope", Long.toString(evidence.runs()),
                "evidenceMaxBytesPerIncident", Long.toString(evidence.bytes()),
                "evidenceMaxFindingsPerIncident", Long.toString(evidence.findings()),
                "ticketsMaxOutstandingPerScope", Long.toString(tickets.outstanding()),
                "ticketsMaxPerScope", Long.toString(tickets.total()));
    }
}
