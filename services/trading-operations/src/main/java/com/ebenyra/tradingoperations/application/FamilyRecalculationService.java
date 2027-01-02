package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Priced;
import com.ebenyra.tradingoperations.domain.Suspension;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Calculates the families of an event again when the pricing policy, the covering model version or a family
 * configuration differs from what was last published. It starts only from what was published and still stands: a model
 * main line is calculated again and any other is carried over with its expiry. What would need a price to be stated
 * again is left to the trader, and lapses.
 */
public class FamilyRecalculationService {

    private static final Logger LOG = LoggerFactory.getLogger(FamilyRecalculationService.class);
    private static final String ACTOR = "trading-operations:recalculation";
    private static final int ATTEMPTS = 3;
    private static final Duration PASS_LIMIT = Duration.ofSeconds(20);

    private final InstructionService instructions;
    private final InstructionStore store;
    private final FamilyStore families;
    private final RecalculationReads reads;
    private final MarketDefinitions definitions;
    private final SuspensionStore suspensions;
    private final UnitOfWork transaction;
    private final FollowGuard guard;
    private final Clock clock;
    private final Standing standing;
    private final int perPass;
    private int next;
    private final List<Instruction.State> outcomes = new ArrayList<>();

    public FamilyRecalculationService(
            InstructionService instructions,
            InstructionStore store,
            FamilyStore families,
            RecalculationReads reads,
            MarketDefinitions definitions,
            SuspensionStore suspensions,
            UnitOfWork transaction,
            FollowGuard guard,
            Clock clock,
            Standing standing,
            int perPass) {
        this.instructions = instructions;
        this.store = store;
        this.families = families;
        this.reads = reads;
        this.definitions = definitions;
        this.suspensions = suspensions;
        this.transaction = transaction;
        this.guard = guard;
        this.clock = clock;
        this.standing = standing;
        this.perPass = perPass;
    }

    /** One bounded pass; a later one goes on where this one stopped. */
    public synchronized List<Instruction.State> recalculate() {
        outcomes.clear();
        Instant end = now().plus(PASS_LIMIT);
        int from = next;
        List<FamilyStore.Target> targets = transaction.readOnly(() -> families.targets(from, perPass));
        int taken = 0;
        for (var target : targets) {
            if (now().isAfter(end)) {
                break;
            }
            taken++;
            try {
                // One that was cut off comes first next time, unless it was first already and would hold the rest.
                if (!recalculate(target, end)) {
                    LOG.warn("Recalculation of event {} did not fit its pass", target.eventId());
                    taken -= taken > 1 ? 1 : 0;
                    break;
                }
            } catch (Problem problem) {
                if (problem.kind() == ErrorKind.UNAVAILABLE) {
                    LOG.debug("Recalculation is tried again: {}", problem.code());
                } else {
                    LOG.warn("Recalculation of event {} was refused: {}", target.eventId(), problem.code());
                }
            } catch (RuntimeException failed) {
                // One event must not keep the others waiting.
                LOG.warn("Recalculation of event {} failed", target.eventId(), failed);
            }
        }
        next = taken == targets.size() && targets.size() < perPass ? 0 : from + taken;
        return List.copyOf(outcomes);
    }

    /**
     * A member of what was last published, with the price then written and the price held now.
     *
     * @param config the family's current configuration, null when none is configured
     */
    private record Member(
            UUID marketId,
            MarketDefinition definition,
            Priced published,
            RecalculationReads.Price held,
            FamilyConfig config) {

        String family() {
            return definition.family().orElse(null);
        }
    }

    /** What an event is judged against: everything here is read, nothing is remembered between passes. */
    private record Now(long policy, RecalculationReads.Board board, Map<UUID, Optional<Integer>> covering) {}

    /** False when the pass ran out of time before the event was judged. */
    private boolean recalculate(FamilyStore.Target target, Instant end) {
        Scope scope = target.scope();
        Optional<Instruction> last =
                transaction.readOnly(() -> store.lastApplied(scope, target.profileId(), target.eventId()));
        if (last.isEmpty()) {
            return true;
        }
        Map<UUID, Priced> published =
                last.get().prices().stream().collect(Collectors.toMap(Priced::marketId, Function.identity()));
        List<UUID> memberIds = transaction.call(
                () -> store.control(scope, target.profileId(), target.eventId()).members());
        Now current = new Now(reads.policyVersion(scope), reads.board(scope, target.eventId()), new HashMap<>());
        List<Member> members = new ArrayList<>();
        List<UUID> withdrawn = new ArrayList<>();
        for (UUID id : memberIds) {
            if (now().isAfter(end)) {
                return false;
            }
            var definition = definitions.find(scope, id).filter(found -> "DEFINED".equals(found.state()));
            if (definition.isEmpty()) {
                withdrawn.add(id);
                continue;
            }
            var price = reads.price(scope, target.profileId(), id);
            if (price.isPresent() && published.containsKey(id)) {
                members.add(new Member(
                        id, definition.get(), published.get(id), price.get(), config(target, definition.get())));
            }
        }
        if (members.stream().allMatch(member -> member.config() == null)
                || members.stream().noneMatch(member -> stale(scope, member, members, last.get(), current))) {
            return true;
        }
        command(target, members, withdrawn, current).ifPresent(command -> send(target, command));
        return true;
    }

    /**
     * Asks once for a change that was applied, and a bounded number of times for one that the owners refused. A refusal
     * because the book is blocked is not one of those times.
     */
    private void send(FamilyStore.Target target, InstructionService.Command command) {
        int attempts = 0;
        int blocked = 0;
        Instant lastBlocked = Instant.MIN;
        for (int number = 1; ; number++) {
            String key = command.idempotencyKey() + "-" + number;
            Optional<Instruction> asked = transaction.readOnly(() -> store.byKey(command.scope(), key));
            if (asked.isEmpty()) {
                if (attempts >= ATTEMPTS || BookBlocked.holds(blocked, lastBlocked, now())) {
                    return;
                }
                var done = instructions.recalculate(command.withKey(key));
                outcomes.add(done.state());
                LOG.info("Recalculation of event {} is {} {}", target.eventId(), done.state(), done.refusalCode());
                return;
            }
            var state = asked.get().state();
            if (state != Instruction.State.FAILED && state != Instruction.State.REJECTED) {
                return;
            }
            if (BookBlocked.unauthorized(asked.get())) {
                continue;
            }
            if (BookBlocked.ended(asked.get())) {
                blocked++;
                lastBlocked = asked.get().decidedAt();
            } else {
                attempts++;
            }
        }
    }

    private FamilyConfig config(FamilyStore.Target target, MarketDefinition definition) {
        if (definition.family().isEmpty()) {
            return null;
        }
        return transaction
                .readOnly(() -> families.latest(
                        target.scope(),
                        target.profileId(),
                        definition.eventId(),
                        definition.templateId(),
                        definition.periodCode(),
                        FamilyConfig.conditionsOf(definition.specifiers())))
                .orElse(null);
    }

    private boolean stale(Scope scope, Member member, List<Member> members, Instruction last, Now current) {
        var published = member.published();
        if (published.policyVersion() != current.policy()) {
            return true;
        }
        if (published.modelId() != null
                && !member.held().derived()
                && "MODEL".equals(member.held().strategy())
                && covering(scope, published.modelId(), current)
                        // Without a covering version there is nothing to calculate with; the offer lapses by itself.
                        .filter(version -> !version.equals(published.modelVersion())
                                || member.held().pricedEventRevision() == null
                                || member.held().pricedEventRevision()
                                        != current.board().eventRevision())
                        .isPresent()) {
            return true;
        }
        var config = member.config();
        if (config == null || member.held().derived()) {
            return false;
        }
        long used = last.publication().families().stream()
                .filter(family -> family.templateId().equals(config.templateId())
                        && family.periodCode().equals(config.periodCode())
                        && family.conditions().equals(config.conditions()))
                .mapToLong(Instruction.FamilyUsed::version)
                .findFirst()
                .orElse(0);
        if (used != config.version()) {
            return true;
        }
        if (!config.enabled() || config.above() + config.below() == 0) {
            return false;
        }
        // No line was ever priced with the version that covers now, as when the first one has just been approved.
        return covering(scope, config.modelId(), current)
                .filter(version -> members.stream()
                        .noneMatch(line -> line.held().derived()
                                && member.family().equals(line.family())
                                && version.equals(line.published().modelVersion())))
                .isPresent();
    }

    private Optional<Integer> covering(Scope scope, UUID model, Now current) {
        return current.covering()
                .computeIfAbsent(
                        model, id -> reads.covering(scope, id, current.board().eventRevision()));
    }

    /** The main lines as they are restated; empty when one of them cannot be restated honestly. */
    private Optional<InstructionService.Command> command(
            FamilyStore.Target target, List<Member> members, List<UUID> withdrawn, Now current) {
        Scope scope = target.scope();
        List<MarketChange> changes = new ArrayList<>();
        // Only what comes from outside: what a calculation itself changes must not make it be asked for again.
        List<Object> basis = new ArrayList<>(List.of(
                target.profileId(),
                target.eventId(),
                current.policy(),
                current.board().eventRevision()));
        Set<String> mainFamilies = new HashSet<>();
        Attribution person = null;
        boolean configured = false;
        boolean usable = false;
        for (Member member : members) {
            if (member.config() != null) {
                // Automatic work acts with the authority of whoever is responsible for the family, for as long as they
                // have it. The attempt is named by that person's entry, so that a takeover is asked anew.
                var config = member.config();
                var work = Work.family(config);
                configured = true;
                boolean authorized = !config.enabled();
                if (config.enabled()) {
                    standing.ask(scope, work, List.of(scope));
                    authorized =
                            transaction.readOnly(() -> standing.verdict(scope, work, config.actor(), List.of(scope)))
                                    == PersonAuthority.Answer.AUTHORIZED;
                }
                var responsible = transaction
                        .readOnly(() -> standing.responsible(scope, work))
                        .orElse(null);
                if (authorized) {
                    usable = true;
                    person = person == null ? responsible : person;
                }
                basis.add(config.version());
                basis.add(authorized);
                basis.add(responsible == null ? "" : responsible.decisionId() + "/" + responsible.subject());
                basis.add(covering(scope, config.modelId(), current).orElse(0));
            }
            basis.add(suspensions
                    .find(scope, target.profileId(), member.marketId())
                    .map(Suspension::version)
                    .orElse(0L));
            var held = member.held();
            if (held.derived()) {
                continue;
            }
            // A newer price that was never published, or one that lapsed, is for its trader to decide. A price that
            // only
            // an instruction made which ended for want of authority does not count as one.
            boolean abandoned = held.version() != member.published().version()
                    && transaction.readOnly(() -> store.abandoned(scope, target.profileId(), target.eventId())).stream()
                            .anyMatch(price ->
                                    price.marketId().equals(member.marketId()) && price.version() == held.version());
            // What it carries over expires as it did before, so a lapsed price stays with its trader.
            if (held.version() != member.published().version() && !abandoned
                    || !held.validUntil().isAfter(now())) {
                LOG.debug("Event {} has a main line that was not left as published", target.eventId());
                return Optional.empty();
            }
            List<MarketChange.Odds> selections = held.selections().stream()
                    .map(odds -> new MarketChange.Odds(odds.key(), null))
                    .toList();
            UUID model = null;
            Integer version = null;
            MarketChange.Strategy strategy;
            if ("MODEL".equals(held.strategy())) {
                strategy = MarketChange.Strategy.MODEL;
                model = held.modelId();
                version = covering(scope, model, current).orElse(null);
                if (version == null) {
                    return Optional.empty();
                }
                basis.add(version);
            } else if (held.policyVersion() == current.policy()) {
                // Carried over, so that it is no newer than it was and expires when it would have.
                strategy = MarketChange.Strategy.CARRIED;
            } else {
                LOG.debug("Event {} has a price that only its trader can state again", target.eventId());
                return Optional.empty();
            }
            if (member.family() != null) {
                mainFamilies.add(member.family());
            }
            changes.add(new MarketChange(
                    member.marketId(),
                    member.definition().revision(),
                    strategy,
                    selections,
                    held.version(),
                    model,
                    version,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
        if (changes.isEmpty()
                || configured && !usable
                || guard.locked(
                        scope,
                        target.profileId(),
                        members.stream().map(Member::marketId).toList(),
                        now())) {
            return Optional.empty();
        }
        // A derived line whose main line is not restated has nothing to be calculated from.
        List<UUID> gone = new ArrayList<>(withdrawn);
        members.stream()
                .filter(member ->
                        member.held().derived() && (member.family() == null || !mainFamilies.contains(member.family())))
                .forEach(member -> gone.add(member.marketId()));
        return Optional.of(new InstructionService.Command(
                scope,
                ACTOR,
                "recalculation-" + RequestHash.of(basis.toArray()),
                "what a family rests on changed",
                target.profileId(),
                Instruction.Type.RECALCULATION,
                current.policy(),
                changes,
                new Instruction.Publication(target.eventId(), current.board().revision(), gone, null),
                person));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
