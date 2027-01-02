package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyMarkets;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowReads;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Observation;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns what a source says into one instruction for all the markets of a rule, or into a recorded reason for doing
 * nothing. The instruction then goes the way of any other: the pricing and publication owners judge it.
 */
public class FollowService {

    private static final Logger LOG = LoggerFactory.getLogger(FollowService.class);
    private static final String ACTOR = "trading-operations:follow";
    private static final Duration PASS_LIMIT = Duration.ofSeconds(20);

    private final InstructionService instructions;
    private final InstructionStore store;
    private final FollowStore follows;
    private final FollowGuard guard;
    private final FollowReads reads;
    private final MarketDefinitions definitions;
    private final FamilyMarkets familyMarkets;
    private final FamilyStore families;
    private final List<String> newlySkipped = new ArrayList<>();
    private final SuspensionStore suspensions;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final int rulesPerPass;
    private int next;

    public FollowService(
            InstructionService instructions,
            InstructionStore store,
            FollowStore follows,
            FollowGuard guard,
            FollowReads reads,
            MarketDefinitions definitions,
            FamilyMarkets familyMarkets,
            FamilyStore families,
            SuspensionStore suspensions,
            UnitOfWork transaction,
            Clock clock,
            int rulesPerPass) {
        this.instructions = instructions;
        this.store = store;
        this.follows = follows;
        this.guard = guard;
        this.reads = reads;
        this.definitions = definitions;
        this.familyMarkets = familyMarkets;
        this.families = families;
        this.suspensions = suspensions;
        this.transaction = transaction;
        this.clock = clock;
        this.rulesPerPass = rulesPerPass;
    }

    /** A reason for not following. */
    private static final class Skipped extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Skipped(String code) {
            super(code, null, false, false);
        }
    }

    /** One bounded pass; answers the codes of what it newly skipped. */
    public synchronized List<String> follow() {
        newlySkipped.clear();
        Instant end = now().plus(PASS_LIMIT);
        int from = next;
        List<FollowStore.Following> batch = transaction.readOnly(() -> follows.following(now(), from, rulesPerPass));
        if (batch.isEmpty() && next > 0) {
            next = 0;
            return List.of();
        }
        int taken = 0;
        for (var following : batch) {
            if (now().isAfter(end)) {
                break;
            }
            taken++;
            try {
                follow(following.scope(), following.rule());
            } catch (RuntimeException failed) {
                // One rule must not keep the others waiting.
                LOG.warn(
                        "Following for profile {} and event {} failed",
                        following.rule().profileId(),
                        following.rule().eventId(),
                        failed);
            }
        }
        next = taken == batch.size() && batch.size() < rulesPerPass ? 0 : next + taken;
        return List.copyOf(newlySkipped);
    }

    private void follow(Scope scope, FollowRule rule) {
        String inputs = "";
        // Asked before each rule: a pass lasts longer than an answer holds.
        guard.ask(scope, List.of(FollowGuard.ask(scope, rule)));
        try {
            Map<UUID, Observation> observed =
                    rule.source().kind() == FollowRule.Kind.PROVIDER ? proposed(scope, rule) : applied(scope, rule);
            if (rule.source().kind() == FollowRule.Kind.BOOK) {
                requireOffered(scope, rule);
            }
            Map<UUID, FollowOrigin.Input> used = new HashMap<>();
            observed.forEach(
                    (market, seen) -> used.put(market, new FollowOrigin.Input(seen.reference(), seen.observedAt())));
            var origin = new FollowOrigin(
                    rule.profileId(),
                    rule.eventId(),
                    rule.version(),
                    observed.values().stream()
                            .map(Observation::observedAt)
                            .min(Instant::compareTo)
                            .orElseThrow(),
                    observed.values().stream()
                            .map(Observation::expiresAt)
                            .filter(java.util.Objects::nonNull)
                            .min(Instant::compareTo)
                            .orElse(null),
                    used);
            var references = observed.values().stream()
                    .map(Observation::reference)
                    .sorted()
                    .toList();
            inputs = RequestHash.of(references.toArray());
            String base = "follow-" + RequestHash.of(rule.profileId(), rule.eventId(), rule.version(), inputs);
            Optional<String> unused = transaction.readOnly(() -> unused(scope, rule, origin, base));
            if (unused.isEmpty()) {
                return;
            }
            String key = unused.get();
            // Asked again when the instruction is recorded; asking here spares the owners what cannot be used.
            var refusal = transaction.readOnly(() -> guard.refusal(scope, origin, guard.controlled(rule), now()));
            if (refusal.isPresent()) {
                // The rule waits; nothing is recorded, so the same input is asked again.
                if (refusal.get().equals(FollowGuard.UNKNOWN)) {
                    return;
                }
                throw new Skipped(refusal.get());
            }
            var person = transaction.readOnly(() -> guard.responsible(scope, rule));
            instructions.follow(command(scope, rule, key, observed, person), origin);
        } catch (Skipped skipped) {
            skip(scope, rule, inputs, skipped.getMessage());
        } catch (Problem problem) {
            // An owner that cannot be reached is asked again; a refusal is recorded.
            if (problem.kind() == ErrorKind.UNAVAILABLE || "INSTRUCTION_IN_PROGRESS".equals(problem.code())) {
                LOG.debug("Following is tried again: {}", problem.code());
                return;
            }
            skip(scope, rule, inputs, problem.code());
        }
    }

    /**
     * The key under which these inputs may be followed now, empty when they are used up or a blocked book is not to be
     * asked again yet. An instruction that ended because the book is blocked used nothing up (F012-02).
     */
    private Optional<String> unused(Scope scope, FollowRule rule, FollowOrigin origin, String base) {
        var blocked = follows.blocked(scope, rule.profileId(), rule.eventId());
        if (BookBlocked.holds(blocked.inARow(), blocked.last(), now())
                || !origin.advances(follows.used(scope, rule.profileId(), rule.eventId()))) {
            return Optional.empty();
        }
        String key = base;
        for (int number = 1; ; number++) {
            Optional<Instruction> asked = store.byKey(scope, key);
            if (asked.isEmpty()) {
                return Optional.of(key);
            }
            if (!BookBlocked.ended(asked.get()) && !BookBlocked.unauthorized(asked.get())) {
                return Optional.empty();
            }
            key = base + "-b" + number;
        }
    }

    private void skip(Scope scope, FollowRule rule, String inputs, String code) {
        if (transaction.call(() -> follows.skipped(scope, rule, inputs, code))) {
            newlySkipped.add(code);
        }
    }

    private InstructionService.Command command(
            Scope scope, FollowRule rule, String key, Map<UUID, Observation> observed, Attribution person) {
        List<MarketChange> changes = new ArrayList<>();
        List<Instruction.Move> moves = new ArrayList<>();
        Set<UUID> withdrawn = new LinkedHashSet<>();
        for (var market : rule.markets()) {
            MarketDefinition definition =
                    definitions.find(scope, market.marketId()).orElseThrow(() -> new Skipped("MARKET_CHANGED"));
            if (definition.revision() != market.marketRevision()) {
                throw new Skipped("MARKET_CHANGED");
            }
            Observation seen = observed.get(market.marketId());
            Target target = market.following()
                    ? follow(scope, rule, market, definition, seen.mainLine(), moves, withdrawn)
                    : new Target(
                            market.marketId(),
                            market.marketRevision(),
                            definition.specifiers().get("line"));
            long version = reads.priceVersion(scope, rule.profileId(), target.marketId());
            UUID model = market.modelled() ? market.modelId() : seen.modelId();
            Integer modelVersion = market.modelled() ? market.modelVersion() : seen.modelVersion();
            List<MarketChange.Odds> selections = market.modelled()
                    ? market.selectionKeys().stream()
                            .map(selection -> new MarketChange.Odds(selection, null))
                            .toList()
                    : seen.selections();
            changes.add(
                    model != null
                            ? new MarketChange(
                                    target.marketId(),
                                    target.revision(),
                                    MarketChange.Strategy.MODEL,
                                    selections,
                                    version,
                                    model,
                                    modelVersion,
                                    null,
                                    null,
                                    null,
                                    null,
                                    null)
                            : new MarketChange(
                                    target.marketId(),
                                    target.revision(),
                                    MarketChange.Strategy.REFERENCE,
                                    selections,
                                    version,
                                    null,
                                    null,
                                    seen.source(),
                                    seen.quotedAt(),
                                    target.line(),
                                    null,
                                    null));
        }
        return new InstructionService.Command(
                scope,
                ACTOR,
                key,
                rule.reason(),
                rule.profileId(),
                Instruction.Type.FOLLOW_SOURCE,
                rule.policyVersion(),
                changes,
                new Instruction.Publication(
                        rule.eventId(),
                        reads.boardRevision(scope, rule.eventId()),
                        List.copyOf(withdrawn),
                        null,
                        moves),
                person);
    }

    private record Target(UUID marketId, int revision, String line) {}

    /**
     * The market of the line that the provider's main line is at now, made if need be. The main line moves to it, and
     * in a family that generates no lines the line that was left is taken down.
     */
    private Target follow(
            Scope scope,
            FollowRule rule,
            FollowRule.Controlled anchor,
            MarketDefinition definition,
            String line,
            List<Instruction.Move> moves,
            Set<UUID> withdrawn) {
        String family = definition.family().orElseThrow(() -> new Skipped("NOT_A_LINE_MARKET"));
        var pointer = transaction.readOnly(() -> store.mainLine(scope, rule.profileId(), rule.eventId(), family));
        UUID from = pointer.map(MainLine::marketId).orElse(null);
        String current = from == null
                ? definition.specifiers().get("line")
                : definitions
                        .find(scope, from)
                        .map(found -> found.specifiers().get("line"))
                        .orElse(null);
        // Judged before any market is found or made, so that a wrong line in a feed leaves nothing behind.
        if (anchor.bounds() == null || !anchor.bounds().permits(current, line)) {
            throw new Skipped("LINE_OUT_OF_BOUNDS");
        }
        if (transaction.readOnly(() -> guard.locked(
                scope,
                rule.profileId(),
                from == null ? List.of(anchor.marketId()) : List.of(anchor.marketId(), from),
                clock.instant()))) {
            throw new Skipped("LOCKED");
        }
        var market =
                familyMarkets.lines(scope, anchor.marketId(), List.of(line)).get(line);
        if (market == null) {
            throw new Skipped("LINE_UNAVAILABLE");
        }
        if (!market.marketId().equals(from)) {
            moves.add(new Instruction.Move(
                    from, market.marketId(), pointer.map(MainLine::revision).orElse(0L), family));
        }
        boolean generated = transaction
                .readOnly(() -> families.latest(
                        scope,
                        rule.profileId(),
                        definition.eventId(),
                        definition.templateId(),
                        definition.periodCode(),
                        FamilyConfig.conditionsOf(definition.specifiers())))
                .isPresent();
        if (!generated) {
            for (UUID member : transaction.call(
                    () -> store.control(scope, rule.profileId(), rule.eventId()).members())) {
                if (!member.equals(market.marketId())
                        && definitions
                                .find(scope, member)
                                .flatMap(MarketDefinition::family)
                                .filter(family::equals)
                                .isPresent()) {
                    withdrawn.add(member);
                }
            }
        }
        return new Target(market.marketId(), market.revision(), line);
    }

    /** Model markets have no observation of their own: they are recalculated when the others move. */
    private Map<UUID, Observation> proposed(Scope scope, FollowRule rule) {
        var source = rule.source();
        Map<UUID, Observation> observed = new LinkedHashMap<>();
        for (var market : rule.markets()) {
            if (market.modelled()) {
                continue;
            }
            var proposals = (market.following()
                            ? reads.lineProposals(scope, market.marketId())
                            : reads.proposals(scope, market.marketId()))
                    .stream()
                            .filter(proposal -> proposal.providerId().equals(source.providerId())
                                    && proposal.streamId().equals(source.streamId()))
                            .toList();
            if (proposals.size() != 1) {
                throw new Skipped(proposals.isEmpty() ? "NO_PROPOSAL" : "AMBIGUOUS_SOURCE");
            }
            var proposal = proposals.getFirst();
            if (proposal.marketRevision() != market.marketRevision()) {
                throw new Skipped("MARKET_CHANGED");
            }
            if (!proposal.american()) {
                throw new Skipped("UNSUPPORTED_FORMAT");
            }
            Instant known = proposal.observedAt().isBefore(proposal.receivedAt())
                    ? proposal.observedAt()
                    : proposal.receivedAt();
            observed.put(
                    market.marketId(),
                    new Observation(
                            market.marketId(),
                            proposal.selections(),
                            source.providerId() + "/" + source.streamId(),
                            proposal.observedAt(),
                            known,
                            proposal.expiresAt(),
                            source.providerId() + "/" + source.streamId() + "/" + proposal.messageId(),
                            null,
                            null,
                            proposal.mainLine()));
        }
        return observed;
    }

    /** A followed price that its own book no longer offers, for whatever reason, is not passed on. */
    private void requireOffered(Scope scope, FollowRule rule) {
        var source = rule.source();
        Scope followed = new Scope(scope.tenantId(), source.bookId());
        for (var market : rule.markets()) {
            if (!market.modelled() && !reads.offered(followed, source.profileId(), market.sourceMarketId())) {
                throw new Skipped("SOURCE_NOT_OFFERED");
            }
        }
    }

    /** What the followed profile last put on offer. */
    private Map<UUID, Observation> applied(Scope scope, FollowRule rule) {
        var source = rule.source();
        Scope followed = new Scope(scope.tenantId(), source.bookId());
        return transaction.readOnly(() -> {
            Instruction last = store.lastApplied(followed, source.profileId(), source.eventId())
                    .orElseThrow(() -> new Skipped("NO_SOURCE_PRICE"));
            Map<UUID, Observation> observed = new LinkedHashMap<>();
            for (var market : rule.markets()) {
                if (market.modelled()) {
                    continue;
                }
                MarketChange change = last.markets().stream()
                        .filter(candidate -> candidate.marketId().equals(market.sourceMarketId()))
                        .findFirst()
                        .orElseThrow(() -> new Skipped("NO_SOURCE_PRICE"));
                if (suspensions
                        .find(followed, source.profileId(), market.sourceMarketId())
                        .filter(Suspension::suspended)
                        .isPresent()) {
                    throw new Skipped("SOURCE_SUSPENDED");
                }
                if (change.strategy() == MarketChange.Strategy.MANUAL_ONE_SIDE
                        || change.strategy() == MarketChange.Strategy.CARRIED
                        || change.strategy() == MarketChange.Strategy.DERIVED) {
                    throw new Skipped("UNSUPPORTED_SOURCE");
                }
                Instant quoted = change.quotedAt() == null ? last.receivedAt() : change.quotedAt();
                observed.put(
                        market.marketId(),
                        new Observation(
                                market.marketId(),
                                change.selections(),
                                change.source() == null ? "book:" + source.bookId() : change.source(),
                                quoted,
                                last.receivedAt(),
                                null,
                                last.id().toString(),
                                change.modelId(),
                                change.modelVersion(),
                                null));
            }
            return observed;
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
