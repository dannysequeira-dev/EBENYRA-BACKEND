package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.service.saga.UnfinishedOperationResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The canonical statements of this service that the recovery control plane keeps as evidence. */
final class RecoveryStatements {

    private RecoveryStatements() {}

    private static CanonicalStatement.Field field(String name, String value) {
        return new CanonicalStatement.Field(name, value);
    }

    private static List<CanonicalStatement.Field> binding(UUID incident, long epoch) {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(field("incident", incident.toString()));
        fields.add(field("epoch", Long.toString(epoch)));
        return fields;
    }

    static byte[] step(UUID incident, long epoch, String owner, UUID operation, String step, String outcome) {
        List<CanonicalStatement.Field> fields = binding(incident, epoch);
        fields.add(field("owner", owner));
        fields.add(field("operation", operation.toString()));
        fields.add(field("step", step));
        fields.add(field("outcome", outcome));
        return new CanonicalStatement("ebenyra-recovery-reassertion/1", fields).bytes();
    }

    /**
     * The end of one pass, as ebenyra-recovery-reassertion-pass/2: the steps that it applied and the inventory of the
     * operations that were unfinished (ADR-024). The pass/1 of earlier versions says nothing of operations and is no
     * longer stated.
     *
     * @param scope {@code ALL} or {@code tenant.book}: what the pass covered
     * @param retrying how many steps could not be answered or were refused while something still progressed, plus
     *     the operations that must be read again (not examined, or without an answer), so that a pass that retries
     *     nothing examined every operation that it began with
     * @param inventoryCount the operations without a final outcome that the pass began with
     * @param inventoryDigest SHA-256 of the sorted lines operation:stepBefore:class:stepAfter of those it examined
     * @param unfinishedAfter the operations still without a final outcome when the pass ended
     * @param examined how many of the inventory the pass examined
     */
    static byte[] pass(
            UUID incident,
            long epoch,
            int pass,
            String scope,
            long progressed,
            long retrying,
            long escalations,
            String escalationsDigest,
            long inventoryCount,
            String inventoryDigest,
            long unfinishedAfter,
            long examined) {
        List<CanonicalStatement.Field> fields = binding(incident, epoch);
        fields.add(field("pass", Integer.toString(pass)));
        fields.add(field("scope", scope));
        fields.add(field("progressed", Long.toString(progressed)));
        fields.add(field("retrying", Long.toString(retrying)));
        fields.add(field("escalations", Long.toString(escalations)));
        fields.add(field("escalations-digest", escalationsDigest));
        fields.add(field("inventory-count", Long.toString(inventoryCount)));
        fields.add(field("inventory-digest", inventoryDigest));
        fields.add(field("unfinished-after", Long.toString(unfinishedAfter)));
        fields.add(field("examined", Long.toString(examined)));
        return new CanonicalStatement("ebenyra-recovery-reassertion-pass/2", fields).bytes();
    }

    /** What one pass concluded about one unfinished operation: ebenyra-recovery-operation/1. */
    static byte[] operation(
            UUID incident, long epoch, int pass, UnfinishedOperationResolver.ExaminedOperation operation) {
        List<CanonicalStatement.Field> fields = binding(incident, epoch);
        fields.add(field("pass", Integer.toString(pass)));
        fields.add(field("operation", operation.operationId().toString()));
        fields.add(field("scope", operation.scope()));
        fields.add(field("type", operation.type()));
        fields.add(field("step-before", operation.before().name()));
        fields.add(field("step-after", operation.after().name()));
        fields.add(field("class", operation.classification().name()));
        fields.add(field("receipts-digest", operation.receiptsDigest()));
        return new CanonicalStatement("ebenyra-recovery-operation/1", fields).bytes();
    }

    static byte[] escalation(Escalation escalation) {
        List<CanonicalStatement.Field> fields = binding(escalation.incidentId(), escalation.epoch());
        fields.add(field("escalation-id", escalation.id()));
        fields.add(field("owner", escalation.owner()));
        fields.add(field("operation", escalation.operationId().toString()));
        fields.add(field("step", escalation.step()));
        fields.add(field("reason", escalation.reason()));
        return new CanonicalStatement("ebenyra-recovery-escalation/1", fields).bytes();
    }

    /** That a later pass applied the step of an escalation. The escalation itself stays in the evidence. */
    static byte[] resolution(UUID incident, long epoch, String escalationId, int pass) {
        List<CanonicalStatement.Field> fields = binding(incident, epoch);
        fields.add(field("escalation-id", escalationId));
        fields.add(field("pass", Integer.toString(pass)));
        return new CanonicalStatement("ebenyra-recovery-escalation-resolution/1", fields).bytes();
    }

    /** @param scope {@code tenant.book} of the run that named the finding */
    static byte[] quarantine(Quarantine quarantine, String scope) {
        List<CanonicalStatement.Field> fields = binding(quarantine.incidentId(), quarantine.epoch());
        fields.add(field("category", quarantine.category().name()));
        fields.add(field("subject", quarantine.subject().toString()));
        fields.add(field("expected-operation", quarantine.expectedOperation().toString()));
        fields.add(field("intent-hash", quarantine.intentHash()));
        fields.add(field("finding-id", quarantine.findingId()));
        fields.add(field("scope", scope));
        return new CanonicalStatement("ebenyra-recovery-quarantine/2", fields).bytes();
    }

    /** That this service holds the quarantine in its own database; the proposal is the digest of its four values. */
    static byte[] quarantineApplied(Quarantine quarantine) {
        List<CanonicalStatement.Field> fields = binding(quarantine.incidentId(), quarantine.epoch());
        fields.add(field("finding-id", quarantine.findingId()));
        fields.add(field(
                "proposal",
                Digests.sha256Hex(String.join(
                        ":",
                        quarantine.category().name(),
                        quarantine.subject().toString(),
                        quarantine.expectedOperation().toString(),
                        quarantine.intentHash()))));
        return new CanonicalStatement("ebenyra-recovery-quarantine-applied/1", fields).bytes();
    }
}
