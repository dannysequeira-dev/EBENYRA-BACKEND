package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.Offering;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The sports, competitions and seasons under which a book offers events now. Nothing without a visible event is named,
 * and the counts do not depend on what a player has filtered.
 */
public class NavigationService {

    private static final List<String> VISIBLE = List.of("SCHEDULED", "IN_PROGRESS");

    private final ProjectionStore store;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final List<UUID> sportOrder;

    public NavigationService(ProjectionStore store, UnitOfWork transaction, Clock clock, List<UUID> sportOrder) {
        this.store = store;
        this.transaction = transaction;
        this.clock = clock;
        this.sportOrder = List.copyOf(sportOrder);
    }

    public record Season(UUID id, String name, int liveEventCount, boolean hasLive) {}

    public record Competition(UUID id, String name, int liveEventCount, boolean hasLive, List<Season> seasons) {
        public Competition {
            seasons = List.copyOf(seasons);
        }
    }

    public record Sport(UUID id, String name, int liveEventCount, boolean hasLive, List<Competition> competitions) {
        public Sport {
            competitions = List.copyOf(competitions);
        }
    }

    public record Navigation(List<Sport> data, long projectionGeneration, Instant asOf) {
        public Navigation {
            data = List.copyOf(data);
        }
    }

    /** Sports with something live come first, then the configured order, then the identifier. */
    public Navigation sports(Scope scope) {
        return transaction.snapshot(() -> {
            if (!store.readable()) {
                throw new Problem(ErrorKind.UNAVAILABLE, "PROJECTION_REBUILDING", "The view is being rebuilt", true);
            }
            Instant now = clock.instant();
            Offering offering = store.offering(scope, VISIBLE, now);
            return new Navigation(tree(offering), store.generation(), now);
        });
    }

    public List<Competition> competitions(Scope scope, UUID sportId) {
        return sports(scope).data().stream()
                .filter(sport -> sport.id().equals(sportId))
                .findFirst()
                .orElseThrow(Problem::notFound)
                .competitions();
    }

    public List<Season> seasons(Scope scope, UUID competitionId) {
        return sports(scope).data().stream()
                .flatMap(sport -> sport.competitions().stream())
                .filter(competition -> competition.id().equals(competitionId))
                .findFirst()
                .orElseThrow(Problem::notFound)
                .seasons();
    }

    private List<Sport> tree(Offering offering) {
        Comparator<Sport> order = Comparator.<Sport, Boolean>comparing(Sport::hasLive)
                .reversed()
                .thenComparingInt(sport -> position(sport.id()))
                .thenComparing(Sport::id);
        return grouped(offering.groups(), Offering.Group::sport).entrySet().stream()
                .map(sport -> {
                    List<Competition> competitions =
                            grouped(sport.getValue(), Offering.Group::competition).entrySet().stream()
                                    .map(competition ->
                                            competition(offering, competition.getKey(), competition.getValue()))
                                    .sorted(Comparator.comparing(Competition::id))
                                    .toList();
                    int live = live(sport.getValue());
                    return new Sport(
                            sport.getKey(),
                            name(offering, sport.getValue(), Offering.Group::sport),
                            live,
                            live > 0,
                            competitions);
                })
                .sorted(order)
                .toList();
    }

    private static Competition competition(Offering offering, UUID id, List<Offering.Group> groups) {
        List<Season> seasons = grouped(groups, Offering.Group::season).entrySet().stream()
                .map(season -> {
                    int live = live(season.getValue());
                    return new Season(
                            season.getKey(), name(offering, season.getValue(), Offering.Group::season), live, live > 0);
                })
                .sorted(Comparator.comparing(Season::id))
                .toList();
        int live = live(groups);
        return new Competition(id, name(offering, groups, Offering.Group::competition), live, live > 0, seasons);
    }

    /** By identifier, whatever revision is pinned; groups without one are left out. */
    private static Map<UUID, List<Offering.Group>> grouped(
            List<Offering.Group> groups, Function<Offering.Group, EventCard.Ref> ref) {
        return groups.stream()
                .filter(group -> ref.apply(group) != null)
                .collect(
                        Collectors.groupingBy(group -> ref.apply(group).id(), LinkedHashMap::new, Collectors.toList()));
    }

    /** The name of the newest revision that a visible event pins. */
    private static String name(
            Offering offering, List<Offering.Group> groups, Function<Offering.Group, EventCard.Ref> ref) {
        return offering.names()
                .get(groups.stream()
                        .map(ref)
                        .max(Comparator.comparingInt(EventCard.Ref::revision))
                        .orElseThrow());
    }

    private static int live(List<Offering.Group> groups) {
        return groups.stream().mapToInt(Offering.Group::live).sum();
    }

    private int position(UUID sport) {
        int at = sportOrder.indexOf(sport);
        return at < 0 ? sportOrder.size() : at;
    }
}
