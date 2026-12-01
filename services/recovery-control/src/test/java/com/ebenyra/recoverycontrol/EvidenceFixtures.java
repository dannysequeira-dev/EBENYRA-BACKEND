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
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(new CanonicalStatement.Field("incident", incident.toString()));
        fields.add(new CanonicalStatement.Field("epoch", Long.toString(epoch)));
        for (int i = 0; i < namesAndValues.length; i += 2) {
            fields.add(new CanonicalStatement.Field(namesAndValues[i], namesAndValues[i + 1]));
        }
        return new CanonicalStatement("ebenyra-recovery-" + type + "/1", fields).bytes();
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
        Arrays.stream(findings).forEach(finding -> values.addAll(List.of("finding", finding)));
        return statement("run", values.toArray(String[]::new));
    }

    public byte[] quarantine(String findingId) {
        return statement(
                "quarantine",
                "category",
                "LOST",
                "subject",
                "subject-" + findingId,
                "expected-operation",
                "operation-" + findingId,
                "intent-hash",
                Digests.sha256Hex(findingId),
                "finding-id",
                findingId);
    }

    public byte[] step(String owner, String operation, String outcome) {
        return statement("reassertion", "owner", owner, "operation", operation, "step", "step-1", "outcome", outcome);
    }

    /** @param escalations the identifiers that stand when the pass ends */
    public byte[] pass(int pass, long progressed, String... escalations) {
        return statement(
                "reassertion-pass",
                "pass",
                Integer.toString(pass),
                "progressed",
                Long.toString(progressed),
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

    public byte[] review(String id) {
        return statement("escalation-review", "escalation-id", id, "disposition", "ACCEPTED");
    }
}
