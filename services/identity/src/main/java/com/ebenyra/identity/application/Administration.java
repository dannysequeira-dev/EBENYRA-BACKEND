package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Signatures;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Permission;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every change of the authority of staff goes through here (T303): the requester is judged, the change is applied or
 * waits for a second person, and what it leaves of the administrators of each tenant is judged before the commit. A
 * change that would break a rule rolls back as a whole.
 */
public class Administration {

    /** What the kinds of change work with. */
    public record Ports(
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            Invitations invitations,
            Secrets secrets,
            Notices notices,
            Signatures signatures,
            Mailer mailer,
            Access access) {}

    private static final Duration PENDING_LIFE = Duration.ofHours(24);

    private static final class NeedsSecond extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private final Actors actors;
    private final Staffing staffing;
    private final Governance governance;
    private final Mailer mailer;
    private final Access access;
    private final Clock clock;
    private final Map<String, ChangeKind> kinds;

    public Administration(
            Actors actors, Staffing staffing, Records records, Ports ports, Bootstrap.Settings settings, Clock clock) {
        this(
                actors,
                staffing,
                ports.governance(),
                ports.mailer(),
                ports.access(),
                clock,
                kinds(staffing, records, ports, settings, clock));
    }

    private Administration(
            Actors actors,
            Staffing staffing,
            Governance governance,
            Mailer mailer,
            Access access,
            Clock clock,
            List<ChangeKind> kinds) {
        this.actors = actors;
        this.staffing = staffing;
        this.governance = governance;
        this.mailer = mailer;
        this.access = access;
        this.clock = clock;
        this.kinds = kinds.stream().collect(Collectors.toMap(ChangeKind::name, Function.identity()));
    }

    private static List<ChangeKind> kinds(
            Staffing staffing, Records records, Ports ports, Bootstrap.Settings settings, Clock clock) {
        Statements statements =
                new Statements(ports.governance(), ports.subjects(), ports.signatures(), settings, clock);
        List<ChangeKind> kinds = new ArrayList<>();
        kinds.addAll(new GrantKinds(
                        staffing,
                        new Approvers(staffing, ports.governance()),
                        ports.governance(),
                        ports.subjects(),
                        ports.invitations(),
                        ports.secrets(),
                        ports.notices(),
                        records,
                        statements,
                        clock)
                .all());
        kinds.addAll(new StaffKinds(
                        staffing,
                        ports.governance(),
                        ports.subjects(),
                        ports.sessions(),
                        ports.factors(),
                        ports.passkeys(),
                        ports.federation(),
                        ports.invitations(),
                        ports.secrets(),
                        ports.notices(),
                        records,
                        statements,
                        clock)
                .all());
        kinds.addAll(new RecoveryKinds(
                        staffing,
                        ports.governance(),
                        ports.subjects(),
                        ports.signatures(),
                        statements,
                        ports.notices(),
                        records,
                        settings,
                        clock)
                .all());
        return kinds;
    }

    /** The change at once, or a pending one when it needs a second person. */
    public Map<String, Object> submit(
            Call call, String handle, String kindName, UUID tenantId, Map<String, String> raw) {
        ChangeKind kind = kinds.get(kindName);
        Map<String, String> data = new HashMap<>(raw);
        data.values().removeIf(value -> value == null);
        resolveActor(tenantId, data);
        try {
            return send(run(call, handle, kind, tenantId, data, false));
        } catch (NeedsSecond needed) {
            return send(run(call, handle, kind, tenantId, data, true));
        }
    }

    /** A tenant names a person by its reference; the change holds the subject. */
    private void resolveActor(UUID tenantId, Map<String, String> data) {
        String reference = data.remove("actor");
        if (reference == null) {
            return;
        }
        UUID subject = actors.snapshot(() -> tenantId == null
                        ? Optional.<UUID>empty()
                        : access.subjectOfActor(tenantId, UUID.fromString(reference)))
                .orElseThrow(() -> Denied.unseen("SUBJECT_UNKNOWN").problem());
        data.put("subject", subject.toString());
    }

    private ChangeKind.Result run(
            Call call, String handle, ChangeKind kind, UUID tenantId, Map<String, String> data, boolean waits) {
        return actors.command(
                call,
                handle,
                operation(kind),
                actor -> new Actors.Touch(kind.tenants(tenantId, data), kind.subjects(tenantId, data)),
                actor -> {
                    ChangeKind.Request request =
                            new ChangeKind.Request(tenantId, data, actor.id(), actor.epoch(), null, call);
                    actors.require(actor, kind.risk());
                    boolean two = kind.judge(request) || waits;
                    if (!two) {
                        return applied(kind, request);
                    }
                    actors.require(actor, Permission.Risk.CRITICAL);
                    Instant now = clock.instant();
                    UUID id = UUID.randomUUID();
                    governance.create(new Governance.Change(
                            id,
                            kind.name(),
                            tenantId,
                            actor.id(),
                            data,
                            "PENDING",
                            now,
                            now.plus(PENDING_LIFE),
                            actor.epoch()));
                    return ChangeKind.Result.done("status", "PENDING", "changeId", id);
                });
    }

    /**
     * The decision of the second person; both are judged again.
     *
     * @param stated the tenant that the decider states to act on, null for the platform
     */
    public Map<String, Object> decide(Call call, String handle, UUID stated, UUID changeId, boolean approve) {
        Governance.Change[] locked = new Governance.Change[1];
        return send(actors.command(
                call,
                handle,
                "change.decide",
                actor -> {
                    locked[0] = governance.lockChange(changeId).orElseThrow(() -> Denied.unseen("CHANGE_UNKNOWN"));
                    ChangeKind kind = kinds.get(locked[0].kind());
                    List<UUID> people = new ArrayList<>(kind.subjects(locked[0].tenantId(), locked[0].payload()));
                    people.add(locked[0].requester());
                    return new Actors.Touch(kind.tenants(locked[0].tenantId(), locked[0].payload()), people);
                },
                actor -> {
                    Governance.Change change = locked[0];
                    ChangeKind kind = kinds.get(change.kind());
                    // A change of another scope than the stated one is not seen from here, nor one that reaches beyond
                    // it.
                    if (!Objects.equals(stated, change.tenantId())
                            || stated != null
                                    && !kind.tenants(change.tenantId(), change.payload()).stream()
                                            .allMatch(tenant -> tenant == null || tenant.equals(stated))) {
                        throw Denied.unseen("CHANGE_UNKNOWN");
                    }
                    if (!"PENDING".equals(change.state())
                            || change.epoch() != actor.epoch()
                            || !change.expiresAt().isAfter(clock.instant())) {
                        throw Denied.conflict("CHANGE_CLOSED");
                    }
                    if (change.requester().equals(actor.id())) {
                        throw Denied.forbidden("SELF_APPROVAL");
                    }
                    actors.require(actor, Permission.Risk.CRITICAL);
                    ChangeKind.Request request = new ChangeKind.Request(
                            change.tenantId(), change.payload(), change.requester(), actor.epoch(), actor.id(), call);
                    kind.judgeSecond(request, actor.id());
                    if (!approve) {
                        governance.decide(changeId, "REJECTED", actor.id(), clock.instant());
                        return ChangeKind.Result.done("status", "REJECTED", "changeId", changeId);
                    }
                    kind.judge(request);
                    governance.decide(changeId, "APPLIED", actor.id(), clock.instant());
                    return applied(kind, request);
                }));
    }

    /** Applies and judges what remains of the administrators of each tenant. */
    private ChangeKind.Result applied(ChangeKind kind, ChangeKind.Request request) {
        Map<UUID, Integer> before = new LinkedHashMap<>();
        Map<UUID, Boolean> marked = new HashMap<>();
        Map<UUID, Boolean> revives = new HashMap<>();
        Map<UUID, Boolean> stated = new HashMap<>();
        for (UUID tenant : kind.tenants(request.tenantId(), request.data())) {
            before.put(tenant, staffing.administrators(tenant).size());
            boolean revival = kind.revivesAdministration(request, tenant);
            revives.put(tenant, revival);
            // The mark reads the directory: only a change that revives administration waits for it.
            boolean mark = revival && tenant != null && staffing.marked(tenant);
            marked.put(tenant, mark);
            // Asked of the state as it was: applying may end what the change names.
            stated.put(tenant, mark && kind.stated(request, tenant));
        }
        ChangeKind.Result result = kind.apply(request);
        before.forEach((tenant, had) -> judgeRemaining(
                kind, request, tenant, had, marked.get(tenant) && !stated.get(tenant), revives.get(tenant)));
        return result;
    }

    private void judgeRemaining(
            ChangeKind kind, ChangeKind.Request request, UUID tenant, int before, boolean marked, boolean revives) {
        int after = staffing.administrators(tenant).size();
        if (marked && revives) {
            // The platform as second person never applies, and fewer than two administrators need a statement.
            boolean own = request.tenantId() == null
                    || request.approver() == null
                    || !staffing.may(request.approver(), "identity:change.approve", Delegation.Reach.platform());
            if (before < 2 || !own) {
                throw Denied.forbidden("TENANT_STATEMENT_REQUIRED");
            }
        }
        if (!kind.protective(request)) {
            if (after == 0 && before > 0) {
                throw Denied.conflict("LAST_ADMINISTRATOR");
            }
            if (after < 2 && after < before && request.approver() == null) {
                throw new NeedsSecond();
            }
        }
        if (tenant != null && after >= 2) {
            if (before < 2 && governance.recoveryKey(tenant).isEmpty()) {
                throw Denied.conflict("RECOVERY_KEY_REQUIRED");
            }
            governance.mark(tenant, clock.instant());
        }
    }

    private static String operation(ChangeKind kind) {
        return "change." + kind.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    private Map<String, Object> send(ChangeKind.Result result) {
        result.mail().forEach(mailer::send);
        Map<String, Object> answer = new LinkedHashMap<>(result.answer());
        answer.putIfAbsent("status", "APPLIED");
        return answer;
    }
}
