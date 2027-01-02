package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.application.port.Markets;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.application.port.Prices;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Publishes one calculation as a whole. Every owner is read outside the transaction; the transaction holds the board of
 * the event, so that taking the event off wins over a publication that was prepared before.
 */
public class PublicationService {

    private final OfferStore offers;
    private final BoardStore boards;
    private final BoardFacts facts;
    private final Prices prices;
    private final Markets markets;
    private final Fixtures fixtures;
    private final IdempotentCommands commands;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;
    private final PublicationFence fence;

    public PublicationService(
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            Markets markets,
            Fixtures fixtures,
            IdempotentCommands commands,
            UnitOfWork transaction,
            Clock clock,
            Duration maxAuthorityAge,
            PublicationFence fence) {
        this.fence = fence;
        this.offers = offers;
        this.boards = boards;
        this.facts = facts;
        this.prices = prices;
        this.markets = markets;
        this.fixtures = fixtures;
        this.commands = commands;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    public record Command(
            Scope scope,
            UUID generationId,
            Long expectedBoardRevision,
            String actor,
            String idempotencyKey,
            String reason,
            List<Assignment> mainLines) {
        public Command {
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
            if (generationId == null || expectedBoardRevision == null) {
                throw Problem.invalid("INVALID_REQUEST", "Name the generation and the board revision that was seen");
            }
            mainLines = mainLines == null ? List.of() : List.copyOf(mainLines);
            if (mainLines.size() > MAX_FAMILIES
                    || mainLines.stream().map(Assignment::familyId).distinct().count() != mainLines.size()) {
                throw Problem.invalid("INVALID_REQUEST", "Each family is named once");
            }
        }
    }

    private static final int MAX_FAMILIES = 50;
    private static final int MAX_MEMBERS = 100;
    private static final int MAX_KNOWN_MEMBERS = 500;

    /**
     * The main line of a family as trading states it for this publication.
     *
     * @param revision of trading's main-line pointer once the publication is applied
     */
    public record Assignment(String familyId, UUID marketId, long revision, List<UUID> marketIds) {
        public Assignment {
            marketIds = marketIds == null
                    ? List.of()
                    : List.copyOf(marketIds.stream().distinct().sorted().toList());
            if (familyId == null
                    || familyId.isBlank()
                    || familyId.length() > 100
                    || familyId.indexOf(0) >= 0
                    || revision < 1
                    || marketIds.size() > MAX_MEMBERS
                    || marketId == null
                    || !marketIds.contains(marketId)) {
                throw Problem.invalid("INVALID_REQUEST", "A main line names its family, market and revision");
            }
        }
    }

    /** @param held markets that got the new price and stay suspended by a trader */
    public record Receipt(UUID generationId, UUID eventId, int opened, int suspended, int held, Refusal refusal) {

        static Receipt refused(UUID generationId, Problem problem) {
            return new Receipt(
                    generationId, null, 0, 0, 0, new Refusal(problem.kind(), problem.code(), problem.getMessage()));
        }

        private Receipt orThrow() {
            if (refusal != null) {
                throw new Problem(refusal.kind(), refusal.code(), refusal.message(), false);
            }
            return this;
        }
    }

    /** Why a publication was refused, kept under its key so that the answer to the key never changes. */
    public record Refusal(ErrorKind kind, String code, String message) {}

    /** What a book offers for a market now. */
    public record View(
            UUID marketId,
            UUID profileId,
            Offer.State state,
            String cause,
            long revision,
            boolean available,
            long priceVersion,
            Instant validUntil,
            List<PricedMarket.Selection> selections) {
        public View {
            selections = List.copyOf(selections);
        }
    }

    /**
     * A refusal is as final as a success: a caller that lost an answer may read either under the same key, and an
     * earlier attempt that is still on its way cannot succeed after the key was answered with a refusal.
     */
    public Receipt publish(Command command) {
        String hash = hash(command);
        try {
            return attempt(command, hash).orThrow();
        } catch (Problem problem) {
            if (problem.kind() == ErrorKind.UNAVAILABLE || "IDEMPOTENCY_CONFLICT".equals(problem.code())) {
                throw problem;
            }
            // Should another attempt have been answered meanwhile, its answer stands.
            return transaction
                    .call(() -> commands.execute(
                            command.scope(),
                            command.idempotencyKey(),
                            hash,
                            Receipt.class,
                            () -> Receipt.refused(command.generationId(), problem)))
                    .orThrow();
        }
    }

    /**
     * Ends a request that its author no longer wants carried out. The key is answered once: with what a first attempt
     * already did, or with a refusal that no attempt still on its way can undo.
     */
    public Receipt withdraw(Command command) {
        String hash = hash(command);
        Problem withdrawn = Problem.conflict("WITHDRAWN", "The publication was withdrawn by its author");
        return transaction
                .call(() -> commands.execute(
                        command.scope(),
                        command.idempotencyKey(),
                        hash,
                        Receipt.class,
                        () -> Receipt.refused(command.generationId(), withdrawn)))
                .orThrow();
    }

    /** Main lines are part of the request only when it names any, so that earlier keys keep their hash. */
    private static String hash(Command command) {
        List<Object> fields =
                new ArrayList<>(List.of(command.generationId(), command.expectedBoardRevision(), command.reason()));
        for (Assignment line : command.mainLines()) {
            fields.add(line.familyId());
            fields.add(line.marketId());
            fields.add(line.revision());
            fields.add(line.marketIds().size());
            fields.addAll(line.marketIds());
        }
        return RequestHash.of(fields.toArray());
    }

    private Receipt attempt(Command command, String hash) {
        Scope scope = command.scope();
        if (transaction.readOnly(() -> boards.answered(scope, command.idempotencyKey()))) {
            return transaction.call(() -> commands.execute(scope, command.idempotencyKey(), hash, Receipt.class, () -> {
                throw new IllegalStateException("A committed command does not run again");
            }));
        }
        List<PricedMarket> generation = prices.generation(scope.tenantId(), scope.bookId(), command.generationId())
                .orElseThrow(Problem::notFound);
        UUID event = generation.getFirst().eventId();
        UUID profile = generation.getFirst().profileId();
        Map<UUID, PricedMarket.Typing> typings = new HashMap<>();
        for (PricedMarket price : generation) {
            if (!price.eventId().equals(event) || !price.profileId().equals(profile)) {
                throw Problem.conflict("MIXED_GENERATION", "A publication covers one event and profile");
            }
            Markets.Definition market = markets.find(scope.tenantId(), scope.bookId(), price.marketId())
                    .orElseThrow(Problem::notFound);
            if (!"DEFINED".equals(market.state()) || market.revision() != price.marketRevision()) {
                throw Problem.conflict("MARKET_CHANGED", "A market is not defined at the priced revision");
            }
            typings.put(price.marketId(), market.typing());
            long current = prices.currentVersion(scope.tenantId(), scope.bookId(), profile, price.marketId())
                    .orElseThrow(Problem::notFound);
            if (current != price.version()) {
                throw Problem.conflict("PRICE_SUPERSEDED", "A price of the generation is not the current one");
            }
        }
        requireMembersOfTheEvent(scope, event, generation, command.mainLines());
        Instant asked = now();
        EventBoard.Sporting sporting =
                fixtures.find(scope.tenantId(), scope.bookId(), event).orElseThrow(Problem::notFound);
        // What the owner stated is kept even when it refuses the publication.
        transaction.run(() -> BoardObservation.record(
                boards, facts, scope, event, sporting, asked, command.actor(), maxAuthorityAge, false));
        return transaction.call(() -> commands.execute(
                scope,
                command.idempotencyKey(),
                hash,
                Receipt.class,
                () -> write(
                        command,
                        event,
                        profile,
                        sporting,
                        asked,
                        generation.stream()
                                .map(price -> price.typed(typings.get(price.marketId())))
                                .toList())));
    }

    public View view(Scope scope, UUID profileId, UUID marketId) {
        // One snapshot, so that the state and the prices are of the same publication.
        return transaction.snapshot(() -> {
            Offer offer = offers.find(scope, profileId, marketId).orElseThrow(Problem::notFound);
            PricedMarket price = offers.published(scope, profileId, marketId).orElseThrow(Problem::notFound);
            EventBoard board = boards.find(scope, price.eventId()).orElseGet(EventBoard::initial);
            Instant now = clock.instant();
            return new View(
                    marketId,
                    profileId,
                    offer.state(),
                    offer.cause(),
                    offer.revision(),
                    offer.available(board, board.visibility(now, maxAuthorityAge), now),
                    offer.version(),
                    offer.validUntil(),
                    price.selections());
        });
    }

    private Receipt write(
            Command command,
            UUID event,
            UUID profile,
            EventBoard.Sporting sporting,
            Instant asked,
            List<PricedMarket> generation) {
        Scope scope = command.scope();
        // Before any other lock of the command.
        fence.requireOpen(scope);
        offers.lockInvalidations(scope, false);
        var invalidated = offers.invalidations(scope);
        // Market statements are locked first, in one order, and before any board.
        for (PricedMarket price : generation.stream()
                .sorted(Comparator.comparing(PricedMarket::marketId))
                .toList()) {
            if (offers.marketStated(scope.tenantId(), price.marketId(), price.marketRevision())
                    > price.marketRevision()) {
                throw Problem.conflict("MARKET_CHANGED", "A market is not defined at the priced revision");
            }
            if (boards.marketQuarantined(price.marketId())) {
                throw Problem.conflict("MARKET_QUARANTINED", "The market owner stated contradicting facts");
            }
            var priced = offers.priceStated(scope, profile, price.marketId(), price.version(), false);
            if (priced.version() > price.version()) {
                throw Problem.conflict("PRICE_SUPERSEDED", "A price of the generation is not the current one");
            }
            if (priced.contradicted()) {
                throw Problem.conflict("PRICE_QUARANTINED", "The pricing owner stated contradicting facts");
            }
            if (offers.tradingSuspended(scope, profile, price.marketId())) {
                throw Problem.conflict("TRADING_SUSPENDED", "A trader holds the market suspended");
            }
            if (invalidated.stream().anyMatch(stated -> stated.covers(price.lineage()))) {
                throw Problem.conflict("PRICE_INVALIDATED", "An owner withdrew what the price depends on");
            }
            var main = price.main();
            if (main != null
                    && generation.stream()
                            .noneMatch(other ->
                                    other.marketId().equals(main.marketId()) && other.version() == main.version())) {
                throw Problem.conflict("MAIN_NOT_OFFERED", "A derived price is published with its main line");
            }
        }
        Instant now = now();
        EventBoard board = BoardObservation.record(
                boards, facts, scope, event, sporting, asked, command.actor(), maxAuthorityAge, false);
        if (boards.quarantined(event)) {
            throw Problem.conflict("EVENT_QUARANTINED", "The event owner stated contradicting facts");
        }
        if (board.revision() != command.expectedBoardRevision()) {
            throw Problem.conflict("REVISION_CONFLICT", "The board has another revision");
        }
        // A price is for one revision of its fixture; one that states none is taken as stale.
        if (generation.stream()
                .anyMatch(price -> !Integer.valueOf(board.ownerRevision()).equals(price.pricedEventRevision()))) {
            throw Problem.conflict("EVENT_REVISION_CHANGED", "A price was made for another revision of the event");
        }
        if (board.visibility(now, maxAuthorityAge) == EventBoard.Visibility.NONE) {
            throw Problem.conflict("EVENT_NOT_OFFERED", "The event is not on the board");
        }
        // Under the lock of the board, and before the offers, so that their reader knows the roles they have.
        for (Assignment line : command.mainLines()) {
            assign(scope, profile, event, line, generation);
        }
        List<UUID> members = generation.stream().map(PricedMarket::marketId).toList();
        var earlierOpen = offers.open(scope, profile, event);
        Set<UUID> heldMains = generation.stream()
                .map(PricedMarket::marketId)
                .filter(id -> offers.find(scope, profile, id).map(Offer::held).orElse(false))
                .collect(Collectors.toSet());
        int held = 0;
        for (PricedMarket price : generation) {
            var earlier = offers.find(scope, profile, price.marketId());
            earlier.ifPresent(Offer::requireNotClosed);
            if (earlier.isPresent() && price.version() <= earlier.get().version()) {
                throw Problem.conflict("STALE_PRICE", "A newer or the same price is published already");
            }
            Instant authority = board.observedAt().plus(maxAuthorityAge);
            Instant until = price.validUntil().isBefore(authority) ? price.validUntil() : authority;
            if (!until.isAfter(now)) {
                throw Problem.conflict("PRICE_EXPIRED", "A price of the generation has expired");
            }
            boolean hold = earlier.map(Offer::held).orElse(false);
            boolean mainHeld =
                    price.main() != null && heldMains.contains(price.main().marketId());
            boolean down = hold || mainHeld;
            Offer offer = new Offer(
                    down ? Offer.State.SUSPENDED : Offer.State.OPEN,
                    hold ? Offer.TRADER_HOLD : mainHeld ? Offer.MAIN_NOT_OFFERED : null,
                    price.version(),
                    earlier.map(Offer::revision).orElse(0L) + 1,
                    board.revision(),
                    until);
            offers.publish(scope, price, offer, command.actor(), command.reason());
            facts.offered(scope, down ? BoardFacts.Change.SUSPENDED : BoardFacts.Change.OPENED, price, offer);
            held += down ? 1 : 0;
        }
        // A profile offers one calculation of an event at a time: every open market that this one does not cover
        // is locked.
        int suspended = 0;
        for (var sibling : earlierOpen.entrySet()) {
            if (!members.contains(sibling.getKey())) {
                Offer locked = sibling.getValue().suspended("SUPERSEDED_GENERATION");
                offers.save(scope, profile, sibling.getKey(), locked, command.actor(), command.reason());
                facts.offered(
                        scope,
                        BoardFacts.Change.SUSPENDED,
                        offers.published(scope, profile, sibling.getKey()).orElseThrow(),
                        locked);
                suspended++;
            }
        }
        return new Receipt(command.generationId(), event, members.size() - held, suspended, held, null);
    }

    /**
     * A main line names markets of the event it is published for, so that it says nothing about another. Asks the market
     * owner, outside any transaction, about those that the calculation does not itself price.
     */
    private void requireMembersOfTheEvent(
            Scope scope, UUID event, List<PricedMarket> generation, List<Assignment> lines) {
        Set<UUID> priced = generation.stream().map(PricedMarket::marketId).collect(Collectors.toSet());
        for (Assignment line : lines) {
            for (UUID member : line.marketIds()) {
                if (!priced.contains(member)
                        && !markets.find(scope.tenantId(), scope.bookId(), member)
                                .map(market -> event.equals(market.eventId()))
                                .orElse(false)) {
                    throw Problem.conflict("MAIN_LINE_CONFLICT", "A main line names markets of the published event");
                }
            }
        }
    }

    private void assign(Scope scope, UUID profile, UUID event, Assignment line, List<PricedMarket> generation) {
        boolean otherMain = generation.stream()
                .anyMatch(price -> price.main() != null
                        && line.marketIds().contains(price.marketId())
                        && !price.main().marketId().equals(line.marketId()));
        var held = offers.mainLine(scope, profile, event, line.familyId());
        if (held.isPresent() && held.get().pointerRevision() > line.revision()) {
            throw Problem.conflict("STALE_MAIN_LINE", "A later main line of the family is published");
        }
        if (otherMain
                || held.isPresent()
                        && held.get().pointerRevision() == line.revision()
                        && !held.get().marketId().equals(line.marketId())) {
            throw Problem.conflict("MAIN_LINE_CONFLICT", "The publication states two main lines of one family");
        }
        Set<UUID> known = new TreeSet<>(line.marketIds());
        held.ifPresent(earlier -> known.addAll(earlier.marketIds()));
        if (held.isPresent()
                && held.get().pointerRevision() == line.revision()
                && held.get().marketIds().size() == known.size()) {
            return;
        }
        if (known.size() > MAX_KNOWN_MEMBERS) {
            throw Problem.conflict("FAMILY_TOO_LARGE", "A family has at most " + MAX_KNOWN_MEMBERS + " markets");
        }
        var next = new FamilyMainLine(
                profile,
                event,
                line.familyId(),
                line.marketId(),
                line.revision(),
                List.copyOf(known),
                held.map(FamilyMainLine::revision).orElse(0L) + 1);
        offers.saveMainLine(scope, next);
        facts.mainLine(scope, next);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
