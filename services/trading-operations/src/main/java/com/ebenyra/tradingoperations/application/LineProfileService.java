package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.LineProfile;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** Versions the registry of pricing profiles, and says which may price. */
public class LineProfileService {

    static final int MOST_PROFILES = 100;

    private final LineProfileStore profiles;
    private final UnitOfWork transaction;
    private final Clock clock;

    public LineProfileService(LineProfileStore profiles, UnitOfWork transaction, Clock clock) {
        this.profiles = profiles;
        this.transaction = transaction;
        this.clock = clock;
    }

    public record Command(
            Scope scope,
            String actor,
            UUID profileId,
            LineProfile.Kind kind,
            String name,
            boolean active,
            long expectedVersion,
            String reason,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                UUID profileId,
                LineProfile.Kind kind,
                String name,
                boolean active,
                long expectedVersion,
                String reason) {
            this(scope, actor, profileId, kind, name, active, expectedVersion, reason, null);
        }
    }

    public record Profiles(List<LineProfile> data) {
        public Profiles {
            data = List.copyOf(data);
        }
    }

    public Profiles list(Scope scope) {
        return transaction.readOnly(() -> new Profiles(profiles.all(scope)));
    }

    public LineProfile set(Command command) {
        String reason = command.reason();
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        LineProfile next = new LineProfile(
                command.profileId(),
                command.kind(),
                command.name(),
                command.expectedVersion() + 1,
                command.active(),
                command.actor(),
                reason,
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        return transaction.call(() -> {
            profiles.orderChanges(command.scope());
            var latest = profiles.latest(command.scope(), next.profileId());
            long version = latest.map(LineProfile::version).orElse(0L);
            if (version != command.expectedVersion()) {
                throw Problem.conflict("STALE_VERSION", "The profile is at version " + version);
            }
            if (latest.filter(held -> held.kind() != next.kind()).isPresent()) {
                throw Problem.conflict("PROFILE_KIND", "A profile keeps its kind");
            }
            if (latest.isEmpty()) {
                var all = profiles.all(command.scope());
                if (all.size() >= MOST_PROFILES) {
                    throw Problem.conflict("TOO_MANY_PROFILES", "A book has at most " + MOST_PROFILES + " profiles");
                }
                if (next.kind() == LineProfile.Kind.MAIN
                        && all.stream().anyMatch(held -> held.kind() == LineProfile.Kind.MAIN)) {
                    throw Problem.conflict("MAIN_PROFILE_EXISTS", "The book already has a MAIN profile");
                }
            }
            profiles.add(command.scope(), next, command.originator());
            return next;
        });
    }

    /** Within the caller's transaction: only a registered, unretired profile may price; there is no fallback. */
    static void requireActive(LineProfileStore profiles, Scope scope, UUID profileId) {
        LineProfile profile = profiles.latest(scope, profileId)
                .orElseThrow(() -> Problem.conflict("PROFILE_UNKNOWN", "The book has no such pricing profile"));
        if (!profile.active()) {
            throw Problem.conflict("PROFILE_RETIRED", "The pricing profile is retired");
        }
    }
}
