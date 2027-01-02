package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.application.port.Publications;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.EventControl;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.HistoryQuery;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MainLine;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Priced;
import com.ebenyra.tradingoperations.domain.Transition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records a trader's instruction, asks the pricing owner outside any transaction and records the decision. While the
 * outcome is unknown the instruction stays RECEIVED, and repeating it with the same key asks again under the same
 * pricing key.
 */
public class InstructionService {

    private static final Duration MAX_PERIOD = Duration.ofDays(31);
    private static final Logger LOG = LoggerFactory.getLogger(InstructionService.class);
    private static final int MAX_RESUMED = 200;
    private static final Duration PASS_LIMIT = Duration.ofSeconds(30);
    private static final String WORKER = "trading-operations:resume";
    private static final String EXPIRED = "EXPIRED_UNPRICED";
    private static final Duration RESUMABLE_UNPRICED = Duration.ofMinutes(5);
    /** How long automatic work, or a price that the fence does not admit, waits before it ends (F012-02). */
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(60);

    static final String AUTHORITY_WAIT = "AUTHORITY_WAIT";

    private final InstructionStore store;
    private final InstructionFacts facts;
    private final Pricing pricing;
    private final Publications publications;
    private final MarketDefinitions definitions;
    private final FamilyExpansion families;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final FollowGuard guard;
    private final LineProfileStore profiles;

    public InstructionService(
            InstructionStore store,
            InstructionFacts facts,
            Pricing pricing,
            Publications publications,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            Clock clock,
            FollowGuard guard,
            FamilyExpansion families,
            LineProfileStore profiles) {
        this.profiles = profiles;
        this.guard = guard;
        this.families = families;
        this.publications = publications;
        this.definitions = definitions;
        this.store = store;
        this.facts = facts;
        this.pricing = pricing;
        this.transaction = transaction;
        this.clock = clock;
    }

    public record Command(
            Scope scope,
            String actor,
            String idempotencyKey,
            String reason,
            UUID profileId,
            Instruction.Type type,
            Long policyVersion,
            List<MarketChange> markets,
            Instruction.Publication publication,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                String idempotencyKey,
                String reason,
                UUID profileId,
                Instruction.Type type,
                Long policyVersion,
                List<MarketChange> markets,
                Instruction.Publication publication) {
            this(scope, actor, idempotencyKey, reason, profileId, type, policyVersion, markets, publication, null);
        }

        Command withKey(String key) {
            return new Command(
                    scope, actor, key, reason, profileId, type, policyVersion, markets, publication, originator);
        }

        public Command {
            if (idempotencyKey == null || !idempotencyKey.matches("[A-Za-z0-9._:-]{1,100}")) {
                throw Problem.invalid("INVALID_REQUEST", "An idempotency key is required");
            }
            markets = markets == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(markets));
        }

        @Override
        public List<MarketChange> markets() {
            return Collections.unmodifiableList(markets);
        }
    }

    public record History(List<Instruction> instructions) {
        public History {
            instructions = List.copyOf(instructions);
        }
    }

    public record MainLines(List<MainLine> data) {
        public MainLines {
            data = List.copyOf(data);
        }
    }

    public Instruction instruct(Command command) {
        if (command.type() == Instruction.Type.FOLLOW_SOURCE || command.type() == Instruction.Type.RECALCULATION) {
            throw Problem.invalid("INVALID_INSTRUCTION", "Only a follow rule makes this type");
        }
        return record(command, null);
    }

    /** An instruction of this service's own recalculation, which a lock stops like every other automatic one. */
    Instruction recalculate(Command command) {
        return record(command, null);
    }

    /** An instruction of a rule, recorded only if nothing has overtaken what it was made from. */
    Instruction follow(Command command, FollowOrigin origin) {
        return record(command, origin);
    }

    private Instruction record(Command command, FollowOrigin origin) {
        Instruction wanted = Instruction.received(
                UUID.randomUUID(),
                command.idempotencyKey(),
                command.profileId(),
                command.type(),
                command.actor(),
                command.reason(),
                command.policyVersion(),
                command.markets(),
                now(),
                command.publication());
        Instruction moved = familyOfAMove(command.scope(), wanted);
        // A repeated key is answered by what was recorded, and no owner is asked about its family again.
        Instruction recorded = transaction
                        .readOnly(() -> store.byKey(command.scope(), moved.idempotencyKey()))
                        .isPresent()
                ? moved
                : families.expand(command.scope(), moved);
        if (command.originator() != null && recorded.publication() != null) {
            // Automatic work that waits for an authority that cannot be told does not hold people up.
            endWaiting(command.scope(), recorded);
        }
        if (recorded.type() == Instruction.Type.RECALCULATION) {
            ask(command.scope(), () -> guard.asks(command.scope(), recorded));
        }
        if (origin != null) {
            ask(command.scope(), () -> guard.asks(command.scope(), origin));
        }
        Instruction current = transaction.call(() -> {
            Instruction assigned = assigned(command.scope(), recorded);
            if (store.insert(command.scope(), assigned, command.originator())) {
                LineProfileService.requireActive(profiles, command.scope(), recorded.profileId());
                if (recorded.publication() != null) {
                    claim(command.scope(), recorded);
                }
                if (recorded.type() == Instruction.Type.RECALCULATION) {
                    blocked(command.scope(), recorded).ifPresent(code -> {
                        throw notNow(code, "What the recalculation rests on does not permit it");
                    });
                }
                if (origin != null) {
                    // Asked while the control row of the claim is held, which a lock takes too.
                    guard.refusal(command.scope(), origin, touched(recorded), now())
                            .ifPresent(code -> {
                                throw notNow(code, "What was followed has been overtaken");
                            });
                    guard.originated(command.scope(), recorded.id(), origin);
                }
                return assigned;
            }
            Instruction known =
                    store.byKey(command.scope(), command.idempotencyKey()).orElseThrow(Problem::notFound);
            // A person is answered by their own instruction only, so that nobody meets the receipt of another.
            var person = command.originator();
            if (!known.requestHash().equals(wanted.requestHash())
                    || person != null && !store.originator(known.id()).equals(Optional.of(person.subject()))) {
                throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The key was used for another instruction");
            }
            return known;
        });
        if (current.state() == Instruction.State.RECEIVED) {
            current = price(command.scope(), current, command.actor());
        }
        return current.state() == Instruction.State.PUBLICATION_PENDING
                ? publish(command.scope(), current, command.actor())
                : current;
    }

    private static Problem notNow(String code, String message) {
        return FollowGuard.UNKNOWN.equals(code)
                ? new Problem(ErrorKind.UNAVAILABLE, code, message, true)
                : Problem.conflict(code, message);
    }

    /** Reads what is to be asked in a transaction, and asks outside it. */
    private void ask(Scope scope, Supplier<List<FollowGuard.Ask>> asks) {
        guard.ask(scope, transaction.readOnly(asks::get));
    }

    /**
     * Ends an automatic instruction of the event that waits because its authority cannot be told. One that may have been
     * sent is settled by what the publication owner says.
     */
    private void endWaiting(Scope scope, Instruction wanted) {
        var publication = wanted.publication();
        Optional<Instruction> held = transaction.call(
                () -> Optional.ofNullable(store.control(scope, wanted.profileId(), publication.eventId())
                                .activeInstructionId())
                        .flatMap(id -> store.byId(scope, id)));
        if (held.isEmpty() || !automatic(held.get())) {
            return;
        }
        Instruction waiting = held.get();
        var origin = waiting.type() == Instruction.Type.FOLLOW_SOURCE
                ? transaction.readOnly(() -> guard.originOf(waiting.id()))
                : Optional.<FollowOrigin>empty();
        ask(scope, () -> origin.map(found -> guard.asks(scope, found)).orElseGet(() -> guard.asks(scope, waiting)));
        var why = transaction.readOnly(() -> origin.isPresent()
                ? guard.overtaken(scope, waiting.id(), touched(waiting), now())
                : blocked(scope, waiting));
        if (!why.equals(Optional.of(FollowGuard.UNKNOWN))) {
            return;
        }
        if (waiting.state() == Instruction.State.RECEIVED) {
            decide(scope, waiting.rejected(AUTHORITY_WAIT, now()), WORKER, true);
        } else if (waiting.state() == Instruction.State.PUBLICATION_PENDING) {
            if (waiting.type() == Instruction.Type.FOLLOW_SOURCE
                    && !transaction.readOnly(() -> guard.sent(waiting.id()))) {
                transaction.call(() -> settle(scope, waiting.failed(AUTHORITY_WAIT), WORKER));
            } else {
                try {
                    conclude(scope, waiting, publications.withdraw(scope, waiting), AUTHORITY_WAIT, WORKER);
                } catch (Problem unknown) {
                    if (unknown.kind() != ErrorKind.UNAVAILABLE) {
                        throw unknown;
                    }
                }
            }
        }
    }

    private static boolean automatic(Instruction instruction) {
        return instruction.type() == Instruction.Type.FOLLOW_SOURCE
                || instruction.type() == Instruction.Type.RECALCULATION;
    }

    private boolean waitedOut(Instruction instruction) {
        Instant since = instruction.decidedAt() == null ? instruction.receivedAt() : instruction.decidedAt();
        return !now().isBefore(since.plus(LONGEST_WAIT));
    }

    /**
     * Learns, before anything is recorded, that both ends of a move are lines of one family of the named event. A
     * repeated key is answered by what was recorded and asks nothing.
     */
    private Instruction familyOfAMove(Scope scope, Instruction wanted) {
        var publication = wanted.publication();
        if (publication == null
                || publication.move() == null
                || transaction
                        .readOnly(() -> store.byKey(scope, wanted.idempotencyKey()))
                        .isPresent()) {
            return wanted;
        }
        var move = publication.move();
        MarketDefinition target = definition(scope, move.toMarketId());
        if (!"DEFINED".equals(target.state())) {
            throw Problem.conflict("MARKET_CHANGED", "The target of the move is not defined");
        }
        int pinned = wanted.markets().stream()
                .filter(change -> change.marketId().equals(move.toMarketId()))
                .findFirst()
                .orElseThrow()
                .marketRevision();
        String family = target.family()
                .orElseThrow(() -> Problem.conflict("NOT_A_LINE_MARKET", "The target market has no line"));
        if (!target.eventId().equals(publication.eventId()) || target.revision() != pinned) {
            throw Problem.conflict("MARKET_CHANGED", "The target is not defined for the event at that revision");
        }
        if (move.fromMarketId() != null
                && !definition(scope, move.fromMarketId()).family().equals(Optional.of(family))) {
            throw Problem.conflict("OTHER_FAMILY", "A move stays within one family of lines");
        }
        return wanted.inFamily(family);
    }

    private MarketDefinition definition(Scope scope, UUID marketId) {
        return definitions.find(scope, marketId).orElseThrow(Problem::notFound);
    }

    /**
     * The main line of each family that the instruction prices, as this publication will leave it: the target of a move,
     * else the line that the pointer names, else for a configured family the line that the odds are stated for. A family
     * with none of these states nothing. Runs in the transaction that records the instruction, under the event's control
     * row, so that no pointer changes meanwhile.
     */
    private Instruction assigned(Scope scope, Instruction instruction) {
        var publication = instruction.publication();
        if (publication == null || publication.mainLines().isEmpty()) {
            return instruction;
        }
        store.control(scope, instruction.profileId(), publication.eventId());
        List<Instruction.MainAssignment> assigned = new ArrayList<>();
        for (var family : publication.mainLines()) {
            var pointer = store.mainLine(scope, instruction.profileId(), publication.eventId(), family.familyId());
            var move = publication.moves().stream()
                    .filter(one -> family.familyId().equals(one.familyId()))
                    .findFirst();
            // The stated line was judged before this transaction; a pointer recorded since decides.
            if (move.isEmpty()
                    && family.marketId() != null
                    && pointer.filter(one -> !one.marketId().equals(family.marketId()))
                            .isPresent()) {
                throw Problem.conflict("NOT_THE_MAIN_LINE", "Odds are stated for the main line of a family only");
            }
            UUID market = move.map(Instruction.Move::toMarketId)
                    .orElseGet(() -> pointer.map(MainLine::marketId).orElse(family.marketId()));
            if (market == null) {
                continue;
            }
            long revision = move.map(one -> one.expectedRevision() + 1)
                    .orElseGet(() -> pointer.map(MainLine::revision).orElse(1L));
            // The line that a move leaves belongs to the family even when it is not priced again.
            List<UUID> members = Stream.concat(
                            family.marketIds().stream(),
                            Stream.concat(Stream.of(market), move.map(Instruction.Move::fromMarketId).stream()))
                    .distinct()
                    .toList();
            assigned.add(new Instruction.MainAssignment(family.familyId(), market, revision, members));
        }
        return instruction.assigning(assigned);
    }

    /** Holds the event for the instruction, in the transaction that records it. */
    private void claim(Scope scope, Instruction instruction) {
        var publication = instruction.publication();
        EventControl control = store.control(scope, instruction.profileId(), publication.eventId());
        if (control.activeInstructionId() != null) {
            throw Problem.conflict(
                    "INSTRUCTION_IN_PROGRESS",
                    "Instruction " + control.activeInstructionId() + " is in flight for the event");
        }
        Set<UUID> covered = new HashSet<>(publication.withdrawnMarketIds());
        instruction.markets().forEach(change -> covered.add(change.marketId()));
        if (!covered.containsAll(control.members())) {
            throw Problem.conflict("INCOMPLETE_FAMILY", "A published market is neither priced nor named as withdrawn");
        }
        // One instruction is in flight for the event, so the pointer seen here is the one that will be replaced.
        if (publication.moves().stream()
                        .map(Instruction.Move::familyId)
                        .distinct()
                        .count()
                != publication.moves().size()) {
            throw Problem.conflict("FAMILY_ONE_MAIN_LINE", "An instruction moves a family's main line once");
        }
        for (var move : publication.moves()) {
            var current = store.mainLine(scope, instruction.profileId(), publication.eventId(), move.familyId());
            long revision = current.map(MainLine::revision).orElse(0L);
            UUID market = current.map(MainLine::marketId).orElse(null);
            if (revision != move.expectedRevision() || !Objects.equals(market, move.fromMarketId())) {
                throw Problem.conflict("STALE_MAIN_LINE", "The main line is not the one that was seen");
            }
        }
        store.control(
                scope,
                instruction.profileId(),
                publication.eventId(),
                new EventControl(instruction.id(), control.members()));
    }

    /** Frees the event; only a published calculation changes which markets it covers. */
    private void release(Scope scope, Instruction instruction) {
        var publication = instruction.publication();
        if (publication == null) {
            return;
        }
        EventControl control = store.control(scope, instruction.profileId(), publication.eventId());
        List<UUID> members = instruction.state() == Instruction.State.APPLIED
                ? instruction.prices().stream().map(Priced::marketId).toList()
                : control.members();
        store.control(scope, instruction.profileId(), publication.eventId(), new EventControl(null, members));
    }

    private Optional<String> blocked(Scope scope, Instruction instruction) {
        return guard.blocked(scope, instruction, touched(instruction), now());
    }

    /** The markets that the instruction prices, takes down or moves a main line away from. */
    private static List<UUID> touched(Instruction instruction) {
        var publication = instruction.publication();
        Stream<UUID> others = publication == null
                ? Stream.empty()
                : Stream.concat(
                        publication.withdrawnMarketIds().stream(),
                        publication.followed().stream()
                                .map(Instruction.Move::fromMarketId)
                                .filter(Objects::nonNull));
        return Stream.concat(marketIds(instruction).stream(), others).distinct().toList();
    }

    private static List<UUID> marketIds(Instruction instruction) {
        return instruction.markets().stream().map(MarketChange::marketId).toList();
    }

    private Instruction publish(Scope scope, Instruction instruction, String actor) {
        Optional<String> withdrawn = Optional.empty();
        // Nothing old goes live after a long wait, whatever held it up: a price nobody waits for is taken back.
        boolean old = WORKER.equals(actor) && automatic(instruction) && waitedOut(instruction);
        // Only the publication owner can say whether it was asked before, so a lock takes the request back from it.
        if (instruction.type() == Instruction.Type.RECALCULATION) {
            ask(scope, () -> guard.asks(scope, instruction));
            Optional<String> stopped = transaction.call(() -> {
                store.control(
                        scope,
                        instruction.profileId(),
                        instruction.publication().eventId());
                return blocked(scope, instruction);
            });
            if (old || stopped.isPresent()) {
                if (!old && stopped.equals(Optional.of(FollowGuard.UNKNOWN)) && !waitedOut(instruction)) {
                    return instruction;
                }
                withdrawn =
                        old || stopped.equals(Optional.of(FollowGuard.UNKNOWN)) ? Optional.of(AUTHORITY_WAIT) : stopped;
            }
        }
        if (instruction.type() == Instruction.Type.FOLLOW_SOURCE) {
            var origin = transaction.readOnly(() -> guard.originOf(instruction.id()));
            origin.ifPresent(found -> ask(scope, () -> guard.asks(scope, found)));
            var sending = transaction.call(() -> {
                store.control(
                        scope,
                        instruction.profileId(),
                        instruction.publication().eventId());
                return old
                        ? new FollowGuard.Sending(guard.sent(instruction.id()), Optional.of(AUTHORITY_WAIT))
                        : guard.beforeSending(scope, instruction.id(), touched(instruction), now());
            });
            if (sending.refusal().isPresent()) {
                String why = sending.refusal().get();
                if (FollowGuard.UNKNOWN.equals(why)) {
                    if (!waitedOut(instruction)) {
                        return instruction;
                    }
                    why = AUTHORITY_WAIT;
                }
                if (!sending.again()) {
                    Instruction refused = instruction.failed(why);
                    return transaction.call(() -> settle(scope, refused, actor));
                }
                withdrawn = Optional.of(why);
            }
        }
        Publications.Outcome outcome;
        try {
            outcome = withdrawn.isPresent()
                    ? publications.withdraw(scope, instruction)
                    : publications.publish(scope, instruction);
        } catch (Problem unknown) {
            if (unknown.kind() != ErrorKind.UNAVAILABLE) {
                throw unknown;
            }
            // A price that the fence has not admitted for so long is not to go on offer when it does again.
            if (withdrawn.isPresent() || !"FENCE_UNCONFIRMED".equals(unknown.code()) || !waitedOut(instruction)) {
                return instruction;
            }
            withdrawn = Optional.of(AUTHORITY_WAIT);
            try {
                outcome = publications.withdraw(scope, instruction);
            } catch (Problem stillUnknown) {
                if (stillUnknown.kind() != ErrorKind.UNAVAILABLE) {
                    throw stillUnknown;
                }
                return instruction;
            }
        }
        return conclude(scope, instruction, outcome, withdrawn.orElse(null), actor);
    }

    /** @param withdrawn why the publication was taken back, null when it was asked for */
    private Instruction conclude(
            Scope scope, Instruction instruction, Publications.Outcome outcome, String withdrawn, String actor) {
        // A withdrawal that was in time is recorded with its reason; one that was not leaves the publication applied.
        if (withdrawn != null
                && outcome instanceof Publications.Outcome.Refused refused
                && "WITHDRAWN".equals(refused.code())) {
            outcome = new Publications.Outcome.Refused(withdrawn);
        }
        Instruction settled = switch (outcome) {
            case Publications.Outcome.Published published -> instruction.applied();
            case Publications.Outcome.Refused refused -> instruction.failed(refused.code());
        };
        return transaction.call(() -> settle(scope, settled, actor));
    }

    private Instruction settle(Scope scope, Instruction settled, String actor) {
        if (!store.settle(scope, settled, actor)) {
            return store.byId(scope, settled.id()).orElseThrow(Problem::notFound);
        }
        if (AUTHORITY_WAIT.equals(settled.refusalCode())) {
            store.endedWaiting(scope, settled.id());
        }
        release(scope, settled);
        facts.settled(scope, settled);
        var applied = settled.state() == Instruction.State.APPLIED
                ? settled.publication().moves()
                : List.<Instruction.Move>of();
        for (var move : applied) {
            var moved = new MainLine(
                    settled.profileId(),
                    settled.publication().eventId(),
                    move.familyId(),
                    move.expectedRevision() + 1,
                    move.toMarketId(),
                    settled.id());
            store.add(scope, moved);
            facts.mainLineMoved(scope, moved);
        }
        if (settled.state() == Instruction.State.APPLIED) {
            assignFirst(scope, settled);
        }
        return settled;
    }

    /** The first publication of a configured family is what gives it a main line. */
    private void assignFirst(Scope scope, Instruction published) {
        var publication = published.publication();
        for (var family : publication.mainLines()) {
            if (family.revision() == 1
                    && store.mainLine(scope, published.profileId(), publication.eventId(), family.familyId())
                            .isEmpty()) {
                var first = new MainLine(
                        published.profileId(),
                        publication.eventId(),
                        family.familyId(),
                        1,
                        family.marketId(),
                        published.id());
                store.add(scope, first);
                facts.mainLineMoved(scope, first);
            }
        }
    }

    /** @param open how many are still unsettled, and how long the oldest of them has waited */
    public record Unsettled(int open, Duration oldest) {}

    public Unsettled unsettled() {
        List<InstructionStore.Open> left = transaction.readOnly(() -> store.unsettled(MAX_RESUMED));
        return new Unsettled(
                left.size(),
                left.isEmpty()
                        ? Duration.ZERO
                        : Duration.between(left.getFirst().instruction().receivedAt(), now()));
    }

    /**
     * Takes up publications that no caller is waiting for. A priced instruction is published as often as needed: the
     * owner judges the board revision and the price's expiry. One that was never priced is priced only while it is
     * young and ended afterwards, so that a trader's old odds are not priced long after they were stated. A pass is
     * bounded in time, and what it does not reach is taken up by the next one.
     */
    public void resume() {
        Instant end = now().plus(PASS_LIMIT);
        for (var open : transaction.readOnly(() -> store.unsettled(MAX_RESUMED))) {
            if (now().isAfter(end)) {
                return;
            }
            Instruction instruction = open.instruction();
            try {
                if (instruction.state() == Instruction.State.RECEIVED) {
                    instruction = price(open.scope(), instruction, WORKER);
                }
                if (instruction.state() == Instruction.State.PUBLICATION_PENDING) {
                    publish(open.scope(), instruction, WORKER);
                }
            } catch (RuntimeException failed) {
                // One instruction must not keep the others waiting; it stays open and is taken up again.
                LOG.warn("Instruction {} could not be taken up", instruction.id(), failed);
            }
        }
    }

    /** Prices an instruction, unless it was to be published and has waited too long for its price. */
    private Instruction price(Scope scope, Instruction instruction, String actor) {
        if (instruction.publication() != null && instruction.receivedAt().isBefore(now().minus(RESUMABLE_UNPRICED))) {
            return decide(scope, instruction.rejected(EXPIRED, now()), actor);
        }
        if (automatic(instruction)) {
            // A lock or a newer decision since the instruction was recorded keeps it from being priced at all.
            var origin = instruction.type() == Instruction.Type.FOLLOW_SOURCE
                    ? transaction.readOnly(() -> guard.originOf(instruction.id()))
                    : Optional.<FollowOrigin>empty();
            ask(
                    scope,
                    () -> origin.map(found -> guard.asks(scope, found))
                            .orElseGet(() -> guard.asks(scope, instruction)));
            Optional<String> refusal = transaction.call(() -> {
                store.control(
                        scope,
                        instruction.profileId(),
                        instruction.publication().eventId());
                return instruction.type() == Instruction.Type.FOLLOW_SOURCE
                        ? guard.overtaken(scope, instruction.id(), touched(instruction), now())
                        : blocked(scope, instruction);
            });
            if (refusal.isPresent()) {
                if (refusal.equals(Optional.of(FollowGuard.UNKNOWN))) {
                    return waitedOut(instruction)
                            ? decide(scope, instruction.rejected(AUTHORITY_WAIT, now()), actor, true)
                            : instruction;
                }
                return decide(scope, instruction.rejected(refusal.get(), now()), actor, true);
            }
        }
        return calculate(scope, instruction, actor);
    }

    public Instruction get(Scope scope, UUID id) {
        return transaction.readOnly(() -> store.byId(scope, id).orElseThrow(Problem::notFound));
    }

    public MainLines mainLines(Scope scope, UUID profileId, UUID eventId) {
        return transaction.readOnly(() -> new MainLines(store.mainLines(scope, profileId, eventId)));
    }

    public record Feed(List<Transition> data) {
        public Feed {
            data = List.copyOf(data);
        }
    }

    /** For the staff ticker: every state of every instruction of a book, read in pages. */
    public Feed feed(Scope scope, Instant since, long after, int limit) {
        if (since == null || after < 0 || limit < 1 || limit > 200) {
            throw Problem.invalid("INVALID_REQUEST", "A page starts at a time and a sequence and holds 1 to 200");
        }
        return transaction.readOnly(() -> new Feed(store.transitions(scope, since, after, limit)));
    }

    public History history(Scope scope, HistoryQuery query, int limit) {
        if (query.marketId() == null && query.from() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A market or a start of the period bounds the history");
        }
        if (query.marketId() == null && query.from().isBefore(now().minus(MAX_PERIOD))) {
            throw Problem.invalid("INVALID_REQUEST", "Without a market the history goes back at most 31 days");
        }
        if (query.source() != null
                && (query.source().isBlank() || query.source().length() > 200)) {
            throw Problem.invalid("INVALID_REQUEST", "A source is named by at most 200 characters");
        }
        if (limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "The limit is between 1 and 100");
        }
        return transaction.readOnly(() -> {
            if (query.after() != null && store.byId(scope, query.after()).isEmpty()) {
                throw Problem.invalid("INVALID_REQUEST", "The instruction to continue after is unknown");
            }
            return new History(store.history(scope, query, limit));
        });
    }

    private Instruction calculate(Scope scope, Instruction instruction, String actor) {
        Pricing.Outcome outcome;
        try {
            outcome = pricing.calculate(scope, instruction);
        } catch (Problem unknown) {
            if (unknown.kind() != ErrorKind.UNAVAILABLE) {
                throw unknown;
            }
            return instruction;
        }
        Instruction decided = switch (outcome) {
            case Pricing.Outcome.Calculated calculated ->
                instruction.calculated(calculated.generationId(), calculated.prices(), now());
            case Pricing.Outcome.Refused refused -> instruction.rejected(refused.code(), now());
        };
        return decide(scope, decided, actor);
    }

    private Instruction decide(Scope scope, Instruction decided, String actor) {
        return decide(scope, decided, actor, false);
    }

    /** @param overtaken whether the decision is this service's own refusal, which pricing knows nothing of */
    private Instruction decide(Scope scope, Instruction decided, String actor, boolean overtaken) {
        return transaction.call(() -> {
            if (!store.decide(scope, decided, actor)) {
                Instruction first = store.byId(scope, decided.id()).orElseThrow(Problem::notFound);
                // It may have been settled since; what counts is whether pricing refused it. A price that arrives
                // after the instruction expired is left unused, and an expiry that comes too late changes nothing.
                if (!overtaken
                        && (first.state() == Instruction.State.REJECTED)
                                != (decided.state() == Instruction.State.REJECTED)
                        && !EXPIRED.equals(first.refusalCode())
                        && !EXPIRED.equals(decided.refusalCode())) {
                    throw new IllegalStateException("The pricing owner gave two outcomes for one instruction");
                }
                return first;
            }
            if (decided.state() == Instruction.State.REJECTED) {
                if (AUTHORITY_WAIT.equals(decided.refusalCode())) {
                    store.endedWaiting(scope, decided.id());
                }
                release(scope, decided);
            }
            facts.decided(scope, decided);
            return decided;
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
