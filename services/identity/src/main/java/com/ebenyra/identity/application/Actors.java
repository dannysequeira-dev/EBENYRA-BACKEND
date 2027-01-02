package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Permission;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * A command of a member of staff, under the lock order of administration: epoch, change, tenant heads (the platform
 * first, then by identifier), subjects by identifier, then the session, which is judged again under these locks. The
 * security chain is written last. A command never runs inside {@code SessionService.act}, which locks the subject first.
 */
public class Actors {

    private static final Duration RECENT = Duration.ofMinutes(5);
    private static final int ATTEMPTS = 3;

    /** Null stands for the platform among the tenants. */
    record Touch(Collection<UUID> tenants, Collection<UUID> subjects) {
        static Touch none() {
            return new Touch(List.of(), List.of());
        }
    }

    record Actor(UUID id, Subjects.Subject subject, Sessions.Session session, long epoch, Assurance enrolled) {}

    private static final class Moved extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Governance governance;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Authorization authorization;
    private final Records records;
    private final Clock clock;

    public Actors(
            UnitOfWork transaction,
            EpochGate epochs,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Authorization authorization,
            Records records,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.governance = governance;
        this.subjects = subjects;
        this.sessions = sessions;
        this.authorization = authorization;
        this.records = records;
        this.clock = clock;
    }

    /**
     * @param touch the rows that the command needs, computed for the actor; it may lock a pending change, and it is asked
     *     again after the locks, so that a tenant that appeared meanwhile starts the command over
     */
    <T> T command(Call call, String handle, String operation, Function<UUID, Touch> touch, Function<Actor, T> work) {
        epochs.requireOpen();
        String digest = handle == null ? null : Digests.sha256Hex(handle);
        UUID[] known = new UUID[1];
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.call(() -> run(digest, known, touch, work));
            } catch (Moved moved) {
                if (attempt >= ATTEMPTS) {
                    throw Refusals.tryLater();
                }
            } catch (Denied denied) {
                audit(call, known[0], operation, denied.reason());
                throw denied.problem();
            }
        }
    }

    private <T> T run(String digest, UUID[] known, Function<UUID, Touch> touch, Function<Actor, T> work) {
        long epoch = epochs.admit();
        Sessions.Session seen = digest == null ? null : sessions.find(digest).orElse(null);
        if (seen == null) {
            throw Refusals.session();
        }
        UUID actor = seen.subjectId();
        known[0] = actor;
        Touch first = touch.apply(actor);
        Set<UUID> tenants = ordered(first.tenants());
        tenants.forEach(governance::lockTenant);
        Set<UUID> people = new TreeSet<>(first.subjects());
        people.add(actor);
        people.forEach(subjects::lock);
        if (!tenants.containsAll(ordered(touch.apply(actor).tenants()))) {
            throw new Moved();
        }
        Sessions.Session session = sessions.find(digest).orElse(null);
        Subjects.Subject subject = subjects.find(actor).orElseThrow();
        if (session == null
                || session.host() != null
                || authorization
                                .liveness(session, subject, epoch, clock.instant())
                                .end()
                        != null) {
            throw Refusals.session();
        }
        Assurance enrolled = authorization.enrolled(actor);
        if (enrolled == Assurance.L1 || session.assurance() == Assurance.L1) {
            throw Denied.forbidden("MFA");
        }
        return work.apply(new Actor(actor, subject, session, epoch, enrolled));
    }

    private static Set<UUID> ordered(Collection<UUID> tenants) {
        List<UUID> sorted = new ArrayList<>(new HashSet<>(tenants));
        sorted.sort(Comparator.nullsFirst(Comparator.<UUID>naturalOrder()));
        return new LinkedHashSet<>(sorted);
    }

    /** A read of one consistent state in the open epoch, for a workload. */
    <T> T snapshot(java.util.function.Supplier<T> work) {
        epochs.requireOpen();
        return transaction.snapshot(work);
    }

    /** SENSITIVE asks for a recent authentication; CRITICAL for one at the highest enrolled level too. */
    void require(Actor actor, Permission.Risk risk) {
        if (risk != Permission.Risk.SENSITIVE && risk != Permission.Risk.CRITICAL) {
            return;
        }
        boolean recent =
                actor.session().authenticatedAt().isAfter(clock.instant().minus(RECENT));
        boolean level = risk == Permission.Risk.SENSITIVE
                || actor.session().assurance().ordinal() >= actor.enrolled().ordinal();
        if (!recent || !level) {
            throw new Denied("STEP_UP", Refusals.stepUp());
        }
    }

    private void audit(Call call, UUID actor, String operation, String reason) {
        if (Objects.isNull(actor)) {
            return;
        }
        transaction.run(() -> {
            long epoch = epochs.admit();
            records.refused(call, epoch, subjects.staffRealm().id(), actor, operation, reason);
        });
    }
}
