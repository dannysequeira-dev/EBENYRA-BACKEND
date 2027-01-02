package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Journal;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** The audit and the facts of the commands of people: identifiers and codes only, never a name, secret or address. */
public class Records {

    private final Journal journal;
    private final Clock clock;

    public Records(Journal journal, Clock clock) {
        this.journal = journal;
        this.clock = clock;
    }

    /** Done by the subject itself, which proved who it is. */
    void done(Call call, long epoch, UUID realmId, UUID subjectId, String operation, String reason) {
        audit(call, epoch, realmId, subjectId, "SUBJECT", subjectId.toString(), operation, true, reason);
    }

    /** Refused in an authenticated session of the subject. */
    void refused(Call call, long epoch, UUID realmId, UUID subjectId, String operation, String reason) {
        audit(call, epoch, realmId, subjectId, "SUBJECT", subjectId.toString(), operation, false, reason);
    }

    /** Somebody who has proven nothing; a subject, if one is meant, is the target only. */
    void anonymous(Call call, long epoch, UUID realmId, UUID target, String operation, boolean done, String reason) {
        audit(call, epoch, realmId, target, "ANONYMOUS", null, operation, done, reason);
    }

    /** Done by a workload on a subject. */
    void workload(Call call, long epoch, UUID realmId, UUID target, String operation, boolean done, String reason) {
        audit(call, epoch, realmId, target, "WORKLOAD", call.presenter(), operation, done, reason);
    }

    private void audit(
            Call call,
            long epoch,
            UUID realmId,
            UUID target,
            String actorKind,
            String actorId,
            String operation,
            boolean done,
            String reason) {
        journal.audit(new Journal.Audit(
                actorKind,
                actorId,
                call.presenter(),
                realmId,
                target == null ? null : target.toString(),
                operation,
                done,
                reason,
                epoch,
                call.correlation(),
                call.coarseSource(),
                clock.instant()));
    }

    /** A change of authority by a member of staff: an entry of the security chain. */
    void authority(
            Call call,
            long epoch,
            UUID actorId,
            String type,
            String aggregateType,
            UUID aggregateId,
            long version,
            UUID tenantId,
            Map<String, String> data) {
        journal.fact(new Journal.Fact(
                type,
                aggregateType,
                aggregateId,
                version,
                tenantId,
                "SUBJECT",
                actorId.toString(),
                call.presenter(),
                data,
                epoch,
                clock.instant()));
    }

    /** A change that the subject made itself. */
    void fact(Call call, long epoch, String type, UUID subjectId, long version, Map<String, String> data) {
        factBy("SUBJECT", subjectId.toString(), call, epoch, type, subjectId, version, data);
    }

    void factBy(
            String actorKind,
            String actorId,
            Call call,
            long epoch,
            String type,
            UUID subjectId,
            long version,
            Map<String, String> data) {
        journal.fact(new Journal.Fact(
                type,
                "Subject",
                subjectId,
                version,
                null,
                actorKind,
                actorId,
                call.presenter(),
                data,
                epoch,
                clock.instant()));
    }
}
