package com.ebenyra.recoverycontrol;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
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

    /**
     * A run/3 of the sequence that the number at the end of the run identifier names: "run-3" holds ticket 3, and it
     * read no pending operation. A test that needs another sequence states it.
     */
    public byte[] run(String scope, String runId, long checkpoint, String status, String... findings) {
        return run(
                Long.parseLong(runId.substring(runId.lastIndexOf('-') + 1)),
                scope,
                runId,
                checkpoint,
                status,
                findings);
    }

    public byte[] run(long sequence, String scope, String runId, long checkpoint, String status, String... findings) {
        long[] counters = counters(status, findings);
        return runWithCounters(sequence, scope, runId, checkpoint, status, counters, findings.length, findings);
    }

    /** The counters say what the status says: a passed run examined every wallet and found nothing. */
    private static long[] counters(String status, String... findings) {
        return switch (status) {
            case "PASSED" -> new long[] {3, 0, 0, 0, 0, 0};
            case "DISCREPANCIES" -> new long[] {3, 0, 0, 0, findings.length, 0};
            case "INCONCLUSIVE" -> new long[] {3, 0, 0, 1, findings.length, 0};
            default -> new long[] {0, 0, 0, 0, findings.length, 0};
        };
    }

    /** A run/2, which states no pending operations: kept and read, and never counted as having read them. */
    public byte[] run2(String scope, String runId, long checkpoint, String status, String... findings) {
        return run2(
                Long.parseLong(runId.substring(runId.lastIndexOf('-') + 1)),
                scope,
                runId,
                checkpoint,
                status,
                findings);
    }

    public byte[] run2(long sequence, String scope, String runId, long checkpoint, String status, String... findings) {
        return runStatement(
                2,
                sequence,
                scope,
                runId,
                checkpoint,
                status,
                counters(status, findings),
                findings.length,
                0,
                null,
                findings);
    }

    /** A run/3 that read these pending operations (identifiers) in its scope. */
    public byte[] runReadingPending(
            String scope, String runId, long checkpoint, String status, List<String> pending, String... findings) {
        return runReadingPending(
                Long.parseLong(runId.substring(runId.lastIndexOf('-') + 1)),
                scope,
                runId,
                checkpoint,
                status,
                pending,
                findings);
    }

    public byte[] runReadingPending(
            long sequence,
            String scope,
            String runId,
            long checkpoint,
            String status,
            List<String> pending,
            String... findings) {
        return runStatement(
                3,
                sequence,
                scope,
                runId,
                checkpoint,
                status,
                counters(status, findings),
                findings.length,
                pending.size(),
                inventoryDigest(pending.stream().sorted().toArray(String[]::new)),
                findings);
    }

    /**
     * A run/3 (that read no pending operation) whose counters and finding count are stated as given, which the control
     * plane may refuse.
     *
     * @param counters consistent, in-flight, uncertain, inconclusive, discrepant, orphans
     */
    public byte[] runWithCounters(
            long sequence,
            String scope,
            String runId,
            long checkpoint,
            String status,
            long[] counters,
            long findingCount,
            String... findings) {
        return runStatement(3, sequence, scope, runId, checkpoint, status, counters, findingCount, 0, null, findings);
    }

    /** @param pendingDigest the digest of the pending operations that the run read, or null for none */
    private byte[] runStatement(
            int version,
            long sequence,
            String scope,
            String runId,
            long checkpoint,
            String status,
            long[] counters,
            long findingCount,
            long pendingCount,
            String pendingDigest,
            String... findings) {
        List<String> values = new ArrayList<>(runFields(scope, runId, checkpoint, status));
        values.addAll(List.of(
                "run-sequence",
                Long.toString(sequence),
                "consistent",
                Long.toString(counters[0]),
                "in-flight",
                Long.toString(counters[1]),
                "uncertain",
                Long.toString(counters[2]),
                "inconclusive",
                Long.toString(counters[3]),
                "discrepant",
                Long.toString(counters[4]),
                "orphans",
                Long.toString(counters[5]),
                "finding-count",
                Long.toString(findingCount)));
        if (version == 3) {
            values.addAll(List.of(
                    "pending-operations",
                    Long.toString(pendingCount),
                    "pending-operations-digest",
                    pendingDigest == null ? EvidenceSet.EMPTY_DIGEST : pendingDigest));
        }
        values.addAll(findingFields(findings));
        return statement("run", version, values.toArray(String[]::new));
    }

    /** A run/1, which no control plane keeps any more but one that kept it before. */
    public byte[] legacyRun(String scope, String runId, long checkpoint, String status, String... findings) {
        List<String> values = new ArrayList<>(runFields(scope, runId, checkpoint, status));
        values.addAll(findingFields(findings));
        return statement("run", 1, values.toArray(String[]::new));
    }

    private static List<String> runFields(String scope, String runId, long checkpoint, String status) {
        return List.of(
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
                Digests.sha256Hex(runId));
    }

    private static List<String> findingFields(String... findings) {
        List<String> values = new ArrayList<>();
        // A finding "id" can be resolved by the quarantine that quarantine(id) states; "id!" is a lost effect of
        // an operation that succeeded, which no quarantine can resolve.
        Arrays.stream(findings).forEach(finding -> {
            // "id#" is a finding about an operation that has a real identifier, as Transactions states one.
            if (finding.endsWith("#")) {
                String id = finding.substring(0, finding.length() - 1);
                values.addAll(List.of(
                        "finding",
                        id,
                        "finding-kind",
                        "UNKNOWN_OPERATION",
                        "finding-proposal",
                        operationProposalOf(id)));
                return;
            }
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
        return values;
    }

    /** The identifier of the operation that the finding "id#" is about. */
    public static String operationOf(String findingId) {
        return java.util
                .UUID
                .nameUUIDFromBytes(findingId.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
    }

    /** The proposal that a run states for the finding "id#", and that operationQuarantine(id) repeats. */
    public static String operationProposalOf(String findingId) {
        String operation = operationOf(findingId);
        return Digests.sha256Hex("OPERATION:" + operation + ":" + operation + ":" + Digests.sha256Hex(findingId));
    }

    /** The quarantine of the finding "id#": an operation with a real identifier, which is both subject and expected. */
    public byte[] operationQuarantine(String findingId) {
        String operation = operationOf(findingId);
        return quarantine(findingId, "OPERATION", operation, operation, Digests.sha256Hex(findingId));
    }

    public byte[] operationApplied(String findingId) {
        return applied(findingId, operationProposalOf(findingId));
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
    public static final String SCOPE = "11111111-1111-4111-8111-111111111111.aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

    public static final String SCOPE_A = SCOPE;
    public static final String SCOPE_B = "22222222-2222-4222-8222-222222222222.bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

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

    /** A pass/2 that began with no unfinished operation and examined none. */
    public byte[] pass(int pass, String scope, long progressed, long retrying, String... escalations) {
        return pass(pass, scope, progressed, retrying, 0, EvidenceSet.EMPTY_DIGEST, 0, 0, escalations);
    }

    /** @param inventoryDigest see {@link #inventoryDigest} */
    public byte[] pass(
            int pass,
            String scope,
            long progressed,
            long retrying,
            long inventoryCount,
            String inventoryDigest,
            long unfinishedAfter,
            long examined,
            String... escalations) {
        return statement(
                "reassertion-pass",
                2,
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
                EvidenceSet.digestOfLines(Arrays.stream(escalations).sorted()),
                "inventory-count",
                Long.toString(inventoryCount),
                "inventory-digest",
                inventoryDigest,
                "unfinished-after",
                Long.toString(unfinishedAfter),
                "examined",
                Long.toString(examined));
    }

    /** A pass/1, which says nothing of operations: read as it always was, and never as a pass that examined them. */
    public byte[] legacyPass(int pass, String scope, long progressed, long retrying, String... escalations) {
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

    public byte[] legacyPass(int pass, long progressed, String... escalations) {
        return legacyPass(pass, "ALL", progressed, 0, escalations);
    }

    /** The digest of the lines {@code operation:stepBefore:class:stepAfter}, as a pass states it. */
    public static String inventoryDigest(String... lines) {
        return EvidenceSet.digestOfLines(Arrays.stream(lines).sorted());
    }

    /** An operation/1 of a pass. The line it contributes to the inventory digest is {@link #line}. */
    public byte[] operation(
            int pass, String operation, String scope, String type, String before, String after, String operationClass) {
        return statement(
                "operation",
                1,
                "pass",
                Integer.toString(pass),
                "operation",
                operation,
                "scope",
                scope,
                "type",
                type,
                "step-before",
                before,
                "step-after",
                after,
                "class",
                operationClass,
                "receipts-digest",
                Digests.sha256Hex(operation + ":" + operationClass));
    }

    public static String line(String operation, String before, String operationClass, String after) {
        return operation + ":" + before + ":" + operationClass + ":" + after;
    }

    public byte[] escalation(String id, String owner, String operation) {
        return escalation(id, owner, operation, "step-1", "REFUSED");
    }

    public byte[] escalation(String id, String owner, String operation, String step, String reason) {
        return statement(
                "escalation",
                "escalation-id",
                id,
                "owner",
                owner,
                "operation",
                operation,
                "step",
                step,
                "reason",
                reason);
    }

    public byte[] resolution(String id, int pass) {
        return statement("escalation-resolution", "escalation-id", id, "pass", Integer.toString(pass));
    }

    public byte[] review(String id) {
        return statement("escalation-review", "escalation-id", id, "disposition", "ACCEPTED");
    }
}
