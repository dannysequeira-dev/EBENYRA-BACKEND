package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.Permission;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** The reads of administration, the bulk end of sessions and what S01 asks before a book changes operator. */
public class Commanding {

    private static final int BULK = 500;

    private final Actors actors;
    private final Staffing staffing;
    private final Governance governance;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Records records;
    private final Clock clock;
    private final Access access;

    public Commanding(
            Actors actors,
            Staffing staffing,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Records records,
            Clock clock,
            Access access) {
        this.actors = actors;
        this.staffing = staffing;
        this.governance = governance;
        this.subjects = subjects;
        this.sessions = sessions;
        this.records = records;
        this.clock = clock;
        this.access = access;
    }

    /** A person may read what they may act on. */
    private void requireAny(UUID actor, Delegation.Reach reach, String... permissions) {
        for (String permission : permissions) {
            if (staffing.may(actor, permission, reach)) {
                return;
            }
        }
        throw Denied.unseen("NO_AUTHORITY");
    }

    private <T> T read(Call call, String handle, String operation, java.util.function.Function<Actors.Actor, T> work) {
        return actors.command(call, handle, operation, actor -> Actors.Touch.none(), work);
    }

    public Map<String, Object> roles(Call call, String handle, UUID tenantId) {
        return read(call, handle, "roles.read", actor -> {
            requireAny(actor.id(), Delegation.Reach.tenant(tenantId), "identity:staff.read", "identity:grant.write");
            return Map.of(
                    "roles",
                    governance.roles(tenantId).stream()
                            .map(role -> Map.of(
                                    "roleId", role.id(),
                                    "version", role.version(),
                                    "name", role.name(),
                                    "template", role.system(),
                                    "withdrawn", role.withdrawn(),
                                    "usable", new TreeSet<>(role.usable()),
                                    "delegable", new TreeSet<>(role.delegable())))
                            .toList());
        });
    }

    /**
     * The grants of a tenant; for a book, the persons with trading authority in it, which the holder of a restriction
     * right of that book may read.
     */
    public Map<String, Object> grants(Call call, String handle, UUID tenantId, UUID bookId) {
        return read(call, handle, "grants.read", actor -> {
            Delegation.Reach reach = staffing.reach(tenantId, bookId);
            requireAny(actor.id(), reach, "identity:staff.read", "identity:restriction.write");
            Instant now = clock.instant();
            List<Map<String, Object>> found = new ArrayList<>();
            for (Governance.Held held : governance.grantsOf(tenantId)) {
                Grant grant = held.grant();
                Set<String> trading = new TreeSet<>(grant.usable());
                trading.removeIf(permission -> !permission.startsWith("trading:") && !permission.startsWith("board:"));
                if (bookId != null
                        && (!grant.inForce(now) || !Delegation.contains(grant, reach) || trading.isEmpty())) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("grantId", held.id());
                // A tenant knows a person by its own reference only (F012-08).
                if (tenantId == null) {
                    entry.put("subjectId", held.subjectId());
                } else {
                    entry.put("actorRef", access.actorRef(tenantId, held.subjectId()));
                }
                entry.put(
                        "name",
                        subjects.find(held.subjectId())
                                .map(Subjects.Subject::email)
                                .orElse(""));
                if (bookId == null) {
                    entry.put("roleId", held.roleId());
                    entry.put("scope", grant.scope().name());
                    entry.put("scopeId", grant.bookId() != null ? grant.bookId() : grant.operatorId());
                    entry.put("expiresAt", Objects.toString(grant.expiresAt(), null));
                    entry.put("confirmed", grant.confirmed());
                } else {
                    entry.put("permissions", trading);
                }
                found.add(entry);
            }
            return Map.of(
                    "grants",
                    found,
                    "usableAdministrators",
                    staffing.administrators(tenantId).size());
        });
    }

    public Map<String, Object> pending(Call call, String handle, UUID tenantId) {
        return read(call, handle, "changes.read", actor -> {
            requireAny(actor.id(), Delegation.Reach.tenant(tenantId), "identity:change.approve", "identity:staff.read");
            Instant now = clock.instant();
            return Map.of(
                    "changes",
                    governance.pending(tenantId).stream()
                            .filter(change -> change.expiresAt().isAfter(now) && change.epoch() == actor.epoch())
                            .map(change -> Map.of(
                                    "changeId", change.id(),
                                    "kind", change.kind(),
                                    "requester", reference(tenantId, change.requester()),
                                    "data", listed(tenantId, change.payload()),
                                    "expiresAt", change.expiresAt().toString()))
                            .toList());
        });
    }

    private UUID reference(UUID tenantId, UUID subjectId) {
        return tenantId == null ? subjectId : access.actorRef(tenantId, subjectId);
    }

    /** The data of a pending change as its readers may see it: no signed text, and no global identifier in a tenant. */
    private Map<String, String> listed(UUID tenantId, Map<String, String> data) {
        Map<String, String> listed = new LinkedHashMap<>(data);
        listed.remove("statement");
        listed.remove("signature");
        for (String name : List.of("subject", "first", "second")) {
            if (tenantId != null && listed.containsKey(name)) {
                listed.put(
                        name,
                        reference(tenantId, UUID.fromString(listed.get(name))).toString());
            }
        }
        return listed;
    }

    /**
     * Ends the sessions of up to 500 listed subjects, or of all staff of a tenant (FS3-2). Grants nothing and unlocks
     * nothing.
     */
    public Map<String, Object> endSessions(
            Call call, String handle, List<UUID> listed, UUID tenantId, String incident, String reason) {
        if (incident == null
                || incident.isBlank()
                || incident.length() > 100
                || reason == null
                || reason.isBlank()
                || (listed.isEmpty() == (tenantId == null))
                || listed.size() > BULK) {
            throw Problem.invalid("REVOCATION_INVALID", "Subjects or a tenant, an incident and a reason are needed");
        }
        return actors.command(
                call,
                handle,
                "staff-sessions.revoke",
                actor -> new Actors.Touch(
                        tenantId == null ? List.of() : List.of(tenantId), new HashSet<>(people(listed, tenantId))),
                actor -> {
                    actors.require(actor, Permission.Risk.NORMAL);
                    if (!staffing.may(actor.id(), "identity:staff-subject.sessions.end", Delegation.Reach.platform())) {
                        throw Denied.forbidden("NO_AUTHORITY");
                    }
                    Instant now = clock.instant();
                    int ended = 0;
                    for (UUID person : people(listed, tenantId)) {
                        var subject = subjects.find(person)
                                .filter(found -> found.realmId()
                                        .equals(subjects.staffRealm().id()));
                        if (subject.isEmpty()) {
                            continue;
                        }
                        int count = sessions.endAll(person, null, "REVOKED_BY_INCIDENT", now);
                        sessions.forgetDevices(person);
                        if (count > 0) {
                            long version = subjects.change(person, subject.get().state());
                            records.authority(
                                    call,
                                    actor.epoch(),
                                    actor.id(),
                                    "SessionsRevoked",
                                    "Subject",
                                    person,
                                    version,
                                    null,
                                    Map.of("incident", incident, "count", Integer.toString(count)));
                        }
                        ended += count;
                    }
                    records.done(
                            call,
                            actor.epoch(),
                            actor.subject().realmId(),
                            actor.id(),
                            "staff-sessions.revoke",
                            "INCIDENT");
                    return Map.<String, Object>of("ended", ended);
                });
    }

    private List<UUID> people(List<UUID> listed, UUID tenantId) {
        List<UUID> people = tenantId == null ? listed : governance.holders(tenantId);
        if (people.size() > BULK) {
            throw Denied.invalid("REVOCATION_TOO_LARGE");
        }
        return people;
    }

    /**
     * How many persons would hold both halves of an incompatible pair if the book changed to that operator. S01 refuses
     * the change then.
     */
    public int conflictsAfterOperatorChange(UUID tenantId, UUID bookId, UUID operatorId) {
        var reach = new Delegation.Reach(Grant.Scope.BOOK, tenantId, bookId, operatorId);
        return actors.snapshot(() -> (int) governance.holders(tenantId).stream()
                .filter(person -> {
                    var grants = staffing.delegation(person).grants().stream()
                            .filter(grant -> Delegation.contains(grant, reach))
                            .toList();
                    return grants.stream().anyMatch(grant -> grant.usable().contains("models:write"))
                            && grants.stream().anyMatch(grant -> grant.usable().contains("models:approve"));
                })
                .count());
    }
}
