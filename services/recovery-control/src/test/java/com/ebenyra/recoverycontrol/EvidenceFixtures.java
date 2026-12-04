package com.ebenyra.recoverycontrol;

import com.ebenyra.platform.core.CanonicalStatement;
import com.ebenyra.platform.core.Digests;
import com.ebenyra.recoverycontrol.domain.EvidenceSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Synthetic evidence statements of one incident, as Reconciliation and Transactions would state them. */
public record EvidenceFixtures(UUID incident, long epoch) {

    private byte[] statement(String type, String... namesAndValues) {
        return statement(type, 1, namesAndValues);
    }

    private byte[] statement(String type, int version, String... namesAndValues) {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(new CanonicalStatement.Field("incident", incident.toString()));
        fields.add(new CanonicalStatement.Field("epoch", Long.toString(epoch)));
        for (int i = 0; i < namesAndValues.length; i += 2) {
            fields.add(new CanonicalStatement.Field(namesAndValues[i], namesAndValues[i + 1]));
        }
        return new CanonicalStatement("ebenyra-recovery-" + type + "/" + version, fields).bytes();
    }

    public byte[] run(String scope, String runId, long checkpoint, String status, String... findings) {
        List<String> values = new ArrayList<>(List.of(
                "scope",
                scope,
                "run-id",
                runId,
                "mode",
                "RECOVERY",
                "checkpoint-sequence",
                Long.toString(checkpoint),
                "status",
                status,
                "run-digest",
                Digests.sha256Hex(runId)));
        // A finding "id" can be resolved by the quarantine that quarantine(id) states; "id!" is a lost effect of
        // an operation that succeeded, which no quarantine can resolve.
        Arrays.stream(findings).forEach(finding -> {
            boolean unresolvable = finding.endsWith("!");
            String named = unresolvable ? finding.substring(0, finding.length() - 1) : finding;
            // "id@other" is a finding about the subject of the finding "other", with its own operation and intent.
            String id = named.contains("@") ? named.substring(0, named.indexOf('@')) : named;
            String subject = named.contains("@") ? named.substring(named.indexOf('@') + 1) : named;
            values.addAll(List.of(
                    "finding",
                    id,
                    "finding-kind",
                    unresolvable ? "MISSING_EFFECT" : "UNKNOWN_OPERATION",
                    "finding-proposal",
                    unresolvable ? "-" : proposalOf(id, subject)));
        });
        return statement("run", values.toArray(String[]::new));
    }

    /** The proposal that a run states for a finding, and that quarantine(id) repeats. */
    public static String proposalOf(String findingId) {
        return proposalOf(findingId, findingId);
    }

    private static String proposalOf(String findingId, String subject) {
        return Digests.sha256Hex(
                "OPERATION:subject-" + subject + ":operation-" + findingId + ":" + Digests.sha256Hex(findingId));
    }

    public byte[] quarantine(String findingId) {
        return quarantine(
                findingId, "OPERATION", "subject-" + findingId, "operation-" + findingId, Digests.sha256Hex(findingId));
    }

    /** The scope of the runs of these fixtures unless a test says otherwise. */
    public static final String SCOPE = "scope-a";

    public byte[] quarantine(
            String findingId, String category, String subject, String expectedOperation, String intentHash) {
        return quarantine(findingId, category, subject, expectedOperation, intentHash, SCOPE);
    }

    public byte[] quarantine(
            String findingId,
            String category,
            String subject,
            String expectedOperation,
            String intentHash,
            String scope) {
        return statement(
                "quarantine",
                2,
                "category",
                category,
                "subject",
                subject,
                "expected-operation",
                expectedOperation,
                "intent-hash",
                intentHash,
                "finding-id",
                findingId,
                "scope",
                scope);
    }

    /** That Transactions applied the quarantine that quarantine(id) states. */
    public byte[] applied(String findingId) {
        return applied(findingId, proposalOf(findingId));
    }

    public byte[] applied(String findingId, String proposal) {
        return statement("quarantine-applied", 1, "finding-id", findingId, "proposal", proposal);
    }

    public byte[] step(String owner, String operation, String outcome) {
        return statement("reassertion", "owner", owner, "operation", operation, "step", "step-1", "outcome", outcome);
    }

    /** @param escalations the identifiers that stand when the pass ends */
    public byte[] pass(int pass, long progressed, String... escalations) {
        return pass(pass, "ALL", progressed, 0, escalations);
    }

    public byte[] pass(int pass, String scope, long progressed, long retrying, String... escalations) {
        return statement(
                "reassertion-pass",
                "pass",
                Integer.toString(pass),
                "scope",
                scope,
                "progressed",
                Long.toString(progressed),
                "retrying",
                Long.toString(retrying),
                "escalations",
                Integer.toString(escalations.length),
                "escalations-digest",
                EvidenceSet.digestOfLines(Arrays.stream(escalations).sorted()));
    }

    public byte[] escalation(String id, String owner, String operation) {
        return statement(
                "escalation",
                "escalation-id",
                id,
                "owner",
                owner,
                "operation",
                operation,
                "step",
                "step-1",
                "reason",
                "REFUSED");
    }

    public byte[] resolution(String id, int pass) {
        return statement("escalation-resolution", "escalation-id", id, "pass", Integer.toString(pass));
    }

    public byte[] review(String id) {
        return statement("escalation-review", "escalation-id", id, "disposition", "ACCEPTED");
    }
}
