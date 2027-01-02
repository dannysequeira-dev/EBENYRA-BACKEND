package com.ebenyra.tenancypolicy.application;

import com.ebenyra.tenancypolicy.application.port.Records;
import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import com.ebenyra.tenancypolicy.domain.Canonical;
import com.ebenyra.tenancypolicy.domain.ChangeAction;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Stores the exact content of a two-person change, its digest and the versions that it expects. */
public class ChangeLedger {

    static final Duration LIFE = Duration.ofDays(7);

    private final Records records;
    private final TransactionContext context;

    public ChangeLedger(Records records, TransactionContext context) {
        this.records = records;
        this.context = context;
    }

    /** @param fields the content of the change in name and value pairs */
    Answer open(Command command, ChangeAction action, UUID tenantId, UUID bookId, Object... fields) {
        Map<String, String> content = new TreeMap<>(Answer.map(fields));
        content.put("action", action.name());
        if (tenantId != null) {
            content.put("tenantId", tenantId.toString());
        }
        if (bookId != null) {
            content.put("bookId", bookId.toString());
        }
        String digest = Canonical.digest(content);
        Instant expires = context.now().plus(LIFE);
        ChangeRequest request = new ChangeRequest(
                UUID.randomUUID(),
                tenantId,
                bookId,
                action,
                content,
                digest,
                command.actor().name(),
                "PENDING",
                context.epochs().security(),
                expires,
                command.actor().kind().name());
        records.add(request, command.reason(), command.actor().origin());
        return new Answer(
                true, Answer.map("changeId", request.id(), "action", action, "digest", digest, "expiresAt", expires));
    }
}
