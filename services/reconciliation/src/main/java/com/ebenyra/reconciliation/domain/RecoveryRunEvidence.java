package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The evidence of one recovery run, in the two forms that the recovery control plane defines: the
 * digest of the canonical run, and the statement that carries the run to the incident. Pure.
 *
 * <p>The digest covers the run, the incident, the epoch, the checkpoint, the scope, the verdict, every
 * counter and every finding with its kind, so that none of them can change without changing it.
 */
public record RecoveryRunEvidence(
        UUID incidentId,
        long epoch,
        long checkpointSequence,
        String scope,
        UUID runId,
        long runSequence,
        RunStatus status,
        RunTotals totals,
        List<String> findings,
        List<UUID> pendingOperations) {

    public static final String MODE = "RECOVERY";
    private static final String DIGEST_TYPE = "ebenyra-recovery-run-digest/3";
    private static final String STATEMENT_TYPE = "ebenyra-recovery-run/3";

    /**
     * @param runSequence the ticket that the control plane issued for this run before it read anything; the control
     *     plane keeps a run only while it holds the highest ticket of its scope
     * @param findings one {@code KIND:discrepancyId:proposal} per finding, where the proposal is the text of
     *     the {@link QuarantineProposal} that may stand for it, or {@link QuarantineProposal#NONE}
     * @param pendingOperations the operations that Transactions listed as pending in the scope of the run, in the
     *     reading that the run judged each wallet by; the control plane compares them with what the last pass of the
     *     reassertion left unfinished
     */
    public RecoveryRunEvidence {
        if (status == RunStatus.RUNNING) {
            throw new IllegalArgumentException("A run that has not finished is no evidence");
        }
        if (runSequence < 1) {
            throw new IllegalArgumentException("A run states the ticket that it holds, which starts at 1");
        }
        // The control plane refuses a status that its counters contradict. Stating one would only lose the evidence,
        // so it is refused here, where the run is still known.
        int unexamined = totals.inFlight() + totals.uncertain() + totals.inconclusive();
        boolean found = totals.discrepant() + totals.orphans() > 0;
        if (((status == RunStatus.PASSED || status == RunStatus.DISCREPANCIES) && unexamined > 0)
                || (status == RunStatus.PASSED && (found || !findings.isEmpty()))
                || (status == RunStatus.DISCREPANCIES && (!found || findings.isEmpty()))) {
            throw new IllegalArgumentException("The status of a run must agree with what it counted");
        }
        if (findings.stream().anyMatch(finding -> finding.split(":", 3).length != 3)) {
            throw new IllegalArgumentException("A finding states its kind, its identifier and its proposal");
        }
        findings = List.copyOf(findings.stream().sorted().toList());
        // One identifier once, in the one order that the digest and the control plane use.
        if (pendingOperations.size() > MAX_PENDING_OPERATIONS) {
            throw new IllegalArgumentException(
                    "A run states at most " + MAX_PENDING_OPERATIONS + " pending operations");
        }
        pendingOperations = List.copyOf(pendingOperations.stream()
                .map(UUID::toString)
                .distinct()
                .sorted()
                .map(UUID::fromString)
                .toList());
    }

    /** A run without pending operations. */
    public RecoveryRunEvidence(
            UUID incidentId,
            long epoch,
            long checkpointSequence,
            String scope,
            UUID runId,
            long runSequence,
            RunStatus status,
            RunTotals totals,
            List<String> findings) {
        this(incidentId, epoch, checkpointSequence, scope, runId, runSequence, status, totals, findings, List.of());
    }

    /** The most pending operations that one statement carries; the control plane bounds the same number. */
    public static final int MAX_PENDING_OPERATIONS = 100_000;

    /** The sorted identifiers as the control plane compares them: one per line, the digest of nothing for none. */
    public String pendingDigest() {
        return Digests.sha256Hex(
                pendingOperations.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining("\n")));
    }

    /**
     * The most findings that one statement carries. A statement is about 175 bytes per finding and the control plane
     * refuses one of more than 1,048,576 bytes; with this limit a statement stays about 875,000 bytes.
     */
    public static final int MAX_FINDINGS = 5_000;

    public static boolean tooMany(int findings) {
        return findings > MAX_FINDINGS;
    }

    public static boolean tooManyPending(int pending) {
        return pending > MAX_PENDING_OPERATIONS;
    }

    public static String scopeOf(Scope scope) {
        return scope.tenantId() + "." + scope.bookId();
    }

    /** SHA-256 of the canonical run. */
    public String digest() {
        StringBuilder text = new StringBuilder(DIGEST_TYPE).append('\n');
        line(text, "run-id", runId.toString());
        line(text, "incident", incidentId.toString());
        line(text, "epoch", Long.toString(epoch));
        line(text, "mode", MODE);
        line(text, "checkpoint-sequence", Long.toString(checkpointSequence));
        line(text, "scope", scope);
        line(text, "run-sequence", Long.toString(runSequence));
        line(text, "status", status.name());
        line(text, "consistent", Integer.toString(totals.consistent()));
        line(text, "in-flight", Integer.toString(totals.inFlight()));
        line(text, "uncertain", Integer.toString(totals.uncertain()));
        line(text, "inconclusive", Integer.toString(totals.inconclusive()));
        line(text, "discrepant", Integer.toString(totals.discrepant()));
        line(text, "orphans", Integer.toString(totals.orphans()));
        line(text, "pending-operations", Integer.toString(pendingOperations.size()));
        line(text, "pending-operations-digest", pendingDigest());
        findings.forEach(finding -> line(text, "finding", finding));
        return Digests.sha256Hex(text.toString());
    }

    /** The statement for the evidence endpoint of the incident. It names each finding by its identifier. */
    public byte[] statement() {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(new CanonicalStatement.Field("incident", incidentId.toString()));
        fields.add(new CanonicalStatement.Field("epoch", Long.toString(epoch)));
        fields.add(new CanonicalStatement.Field("scope", scope));
        fields.add(new CanonicalStatement.Field("run-id", runId.toString()));
        fields.add(new CanonicalStatement.Field("mode", MODE));
        fields.add(new CanonicalStatement.Field("checkpoint-sequence", Long.toString(checkpointSequence)));
        fields.add(new CanonicalStatement.Field("status", status.name()));
        fields.add(new CanonicalStatement.Field("run-digest", digest()));
        fields.add(new CanonicalStatement.Field("run-sequence", Long.toString(runSequence)));
        fields.add(new CanonicalStatement.Field("consistent", Integer.toString(totals.consistent())));
        fields.add(new CanonicalStatement.Field("in-flight", Integer.toString(totals.inFlight())));
        fields.add(new CanonicalStatement.Field("uncertain", Integer.toString(totals.uncertain())));
        fields.add(new CanonicalStatement.Field("inconclusive", Integer.toString(totals.inconclusive())));
        fields.add(new CanonicalStatement.Field("discrepant", Integer.toString(totals.discrepant())));
        fields.add(new CanonicalStatement.Field("orphans", Integer.toString(totals.orphans())));
        fields.add(new CanonicalStatement.Field("finding-count", Integer.toString(findings.size())));
        fields.add(new CanonicalStatement.Field("pending-operations", Integer.toString(pendingOperations.size())));
        fields.add(new CanonicalStatement.Field("pending-operations-digest", pendingDigest()));
        // Each finding is three fields in this order: its identifier, its kind and the quarantine proposal. The
        // control plane compares a quarantine with the proposal and nothing else.
        findings.forEach(finding -> {
            String[] parts = finding.split(":", 3);
            fields.add(new CanonicalStatement.Field("finding", parts[1]));
            fields.add(new CanonicalStatement.Field("finding-kind", parts[0]));
            fields.add(new CanonicalStatement.Field("finding-proposal", parts[2]));
        });
        return new CanonicalStatement(STATEMENT_TYPE, fields).bytes();
    }

    private static void line(StringBuilder text, String name, String value) {
        text.append(name).append('=').append(value).append('\n');
    }
}
