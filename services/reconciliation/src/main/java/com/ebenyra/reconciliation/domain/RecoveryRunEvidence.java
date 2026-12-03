package com.ebenyra.reconciliation.domain;

import com.ebenyra.platform.core.CanonicalStatement;
import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.Scope;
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
        RunStatus status,
        RunTotals totals,
        List<String> findings) {

    public static final String MODE = "RECOVERY";
    private static final String DIGEST_TYPE = "ebenyra-recovery-run-digest/1";
    private static final String STATEMENT_TYPE = "ebenyra-recovery-run/1";

    /**
     * @param findings one {@code KIND:discrepancyId} per finding
     */
    public RecoveryRunEvidence {
        if (status == RunStatus.RUNNING) {
            throw new IllegalArgumentException("A run that has not finished is no evidence");
        }
        findings = List.copyOf(findings.stream().sorted().toList());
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
        line(text, "status", status.name());
        line(text, "consistent", Integer.toString(totals.consistent()));
        line(text, "in-flight", Integer.toString(totals.inFlight()));
        line(text, "uncertain", Integer.toString(totals.uncertain()));
        line(text, "inconclusive", Integer.toString(totals.inconclusive()));
        line(text, "discrepant", Integer.toString(totals.discrepant()));
        line(text, "orphans", Integer.toString(totals.orphans()));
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
        findings.forEach(finding ->
                fields.add(new CanonicalStatement.Field("finding", finding.substring(finding.indexOf(':') + 1))));
        return new CanonicalStatement(STATEMENT_TYPE, fields).bytes();
    }

    private static void line(StringBuilder text, String name, String value) {
        text.append(name).append('=').append(value).append('\n');
    }
}
