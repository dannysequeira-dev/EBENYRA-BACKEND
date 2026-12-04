package com.ebenyra.transactions.application;

import com.ebenyra.platform.core.CanonicalStatement;
import com.ebenyra.transactions.domain.Escalation;
import com.ebenyra.transactions.domain.Quarantine;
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
     * The end of one pass.
     *
     * @param scope {@code ALL} or {@code tenant.book}: what the pass covered
     * @param retrying how many steps could not be answered or were refused while something still progressed
     */
    static byte[] pass(
            UUID incident,
            long epoch,
            int pass,
            String scope,
            long progressed,
            long retrying,
            long escalations,
            String escalationsDigest) {
        List<CanonicalStatement.Field> fields = binding(incident, epoch);
        fields.add(field("pass", Integer.toString(pass)));
        fields.add(field("scope", scope));
        fields.add(field("progressed", Long.toString(progressed)));
        fields.add(field("retrying", Long.toString(retrying)));
        fields.add(field("escalations", Long.toString(escalations)));
        fields.add(field("escalations-digest", escalationsDigest));
        return new CanonicalStatement("ebenyra-recovery-reassertion-pass/1", fields).bytes();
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

    static byte[] quarantine(Quarantine quarantine) {
        List<CanonicalStatement.Field> fields = binding(quarantine.incidentId(), quarantine.epoch());
        fields.add(field("category", quarantine.category().name()));
        fields.add(field("subject", quarantine.subject().toString()));
        fields.add(field("expected-operation", quarantine.expectedOperation().toString()));
        fields.add(field("intent-hash", quarantine.intentHash()));
        fields.add(field("finding-id", quarantine.findingId()));
        return new CanonicalStatement("ebenyra-recovery-quarantine/1", fields).bytes();
    }
}
