package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyMarkets;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.LinePrices;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Work;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Adds the alternate lines of a configured family to the instruction that prices its main line, so that they are
 * calculated and published together. Lines that the family no longer has are named as withdrawn.
 */
public class FamilyExpansion {

    private final FamilyStore families;
    private final MarketDefinitions definitions;
    private final FamilyMarkets markets;
    private final LinePrices prices;
    private final InstructionStore instructions;
    private final UnitOfWork transaction;
    private final Standing standing;

    public FamilyExpansion(
            FamilyStore families,
            MarketDefinitions definitions,
            FamilyMarkets markets,
            LinePrices prices,
            InstructionStore instructions,
            UnitOfWork transaction,
            Standing standing) {
        this.standing = standing;
        this.families = families;
        this.definitions = definitions;
        this.markets = markets;
        this.prices = prices;
        this.instructions = instructions;
        this.transaction = transaction;
    }

    private record Main(MarketChange change, MarketDefinition definition, FamilyConfig config) {}

    /** The instruction as it is to be recorded. Owners are asked outside any transaction. */
    Instruction expand(Scope scope, Instruction wanted) {
        var publication = wanted.publication();
        if (publication == null) {
            return wanted;
        }
        Map<String, Set<UUID>> inFamilies = new LinkedHashMap<>();
        List<Main> mains = mains(scope, wanted, inFamilies);
        if (mains.isEmpty()) {
            return assigning(wanted, inFamilies, mains);
        }
        List<MarketChange> expanded = new ArrayList<>(wanted.markets());
        Set<UUID> priced = new HashSet<>();
        wanted.markets().forEach(change -> priced.add(change.marketId()));
        // A family whose responsible person cannot be confirmed counts as a family without lines.
        List<Main> lined =
                mains.stream().filter(main -> usable(scope, main.config())).toList();
        for (Main main : lined) {
            expanded.addAll(lines(scope, wanted, main, priced));
        }
        Set<UUID> withdrawn = new LinkedHashSet<>(publication.withdrawnMarketIds());
        List<UUID> members = transaction.call(() -> instructions
                .control(scope, wanted.profileId(), publication.eventId())
                .members());
        for (UUID member : members) {
            if (!priced.contains(member) && !withdrawn.contains(member) && ofAnyFamily(scope, member, mains)) {
                withdrawn.add(member);
            }
        }
        var instruction = wanted.expanded(
                expanded,
                List.copyOf(withdrawn),
                lined.stream()
                        .map(main -> new Instruction.FamilyUsed(
                                main.config().templateId(),
                                main.config().periodCode(),
                                main.config().conditions(),
                                main.config().version(),
                                main.config().actor()))
                        .toList());
        for (MarketChange change : expanded) {
            if (change.mainMarketId() != null) {
                mains.stream()
                        .filter(main -> main.change().marketId().equals(change.mainMarketId()))
                        .forEach(main -> inFamilies
                                .get(main.definition().family().orElseThrow())
                                .add(change.marketId()));
            }
        }
        return assigning(instruction, inFamilies, mains);
    }

    /** Whether lines may be priced for the family. A stopped one has none, and nobody is asked about it. */
    private boolean usable(Scope scope, FamilyConfig config) {
        if (!config.enabled() || config.above() + config.below() == 0) {
            return true;
        }
        var work = Work.family(config);
        standing.ask(scope, work, List.of(scope));
        return transaction.readOnly(() -> standing.verdict(scope, work, config.actor(), List.of(scope)))
                == PersonAuthority.Answer.AUTHORIZED;
    }

    /**
     * Names the families that the instruction prices, and for a configured one the line that it states odds for. Which
     * line is the main one is settled with the pointer, when the instruction is recorded.
     */
    private static Instruction assigning(Instruction instruction, Map<String, Set<UUID>> families, List<Main> mains) {
        Map<String, UUID> stated = new HashMap<>();
        mains.forEach(main -> stated.put(
                main.definition().family().orElseThrow(), main.change().marketId()));
        return instruction.assigning(families.entrySet().stream()
                .map(family -> new Instruction.MainAssignment(
                        family.getKey(), stated.get(family.getKey()), 0, List.copyOf(family.getValue())))
                .toList());
    }

    /** The markets of the instruction that are the main line of a configured family, at most one for each. */
    private List<Main> mains(Scope scope, Instruction wanted, Map<String, Set<UUID>> inFamilies) {
        List<Main> mains = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // The new main line of each family that is being moved.
        Map<String, UUID> moved = new HashMap<>();
        for (var move : wanted.publication().moves()) {
            definitions
                    .find(scope, move.toMarketId())
                    .flatMap(MarketDefinition::family)
                    .ifPresent(family -> moved.put(family, move.toMarketId()));
        }
        for (MarketChange change : wanted.markets()) {
            MarketDefinition definition =
                    definitions.find(scope, change.marketId()).orElseThrow(Problem::notFound);
            String family = definition.family().orElse(null);
            if (family == null) {
                continue;
            }
            inFamilies.computeIfAbsent(family, unused -> new LinkedHashSet<>()).add(change.marketId());
            var config = transaction.readOnly(() -> families.latest(
                    scope,
                    wanted.profileId(),
                    definition.eventId(),
                    definition.templateId(),
                    definition.periodCode(),
                    FamilyConfig.conditionsOf(definition.specifiers())));
            if (config.isEmpty()) {
                continue;
            }
            // A move states the new main line only; the line it leaves is calculated like every other.
            boolean moving = moved.containsKey(family);
            if (moving && !change.marketId().equals(moved.get(family))) {
                throw Problem.conflict("NOT_THE_MAIN_LINE", "Odds are stated for the main line of a family only");
            }
            if (!seen.add(family)) {
                throw Problem.invalid("FAMILY_ONE_MAIN_LINE", "An instruction states one line of a family");
            }
            if (!moving) {
                requireMainLine(scope, wanted, change, definition, family);
            }
            mains.add(new Main(change, definition, config.get()));
        }
        return mains;
    }

    /** Odds are stated for the main line only; another line becomes the main one by a move. */
    private void requireMainLine(
            Scope scope, Instruction wanted, MarketChange change, MarketDefinition definition, String family) {

        var pointer = transaction.readOnly(
                () -> instructions.mainLine(scope, wanted.profileId(), definition.eventId(), family));
        // The pointer decides where there is one: a refused publication can leave its market with a derived price.
        boolean other = pointer.isPresent()
                ? !pointer.get().marketId().equals(change.marketId())
                : prices.held(scope, wanted.profileId(), change.marketId()).derived();
        if (other) {
            throw Problem.conflict("NOT_THE_MAIN_LINE", "Odds are stated for the main line of a family only");
        }
    }

    private List<MarketChange> lines(Scope scope, Instruction wanted, Main main, Set<UUID> priced) {
        List<MarketChange> lines = new ArrayList<>();
        List<UUID> withdrawn = wanted.publication().withdrawnMarketIds();
        var planned = main.config().alternates(main.definition().specifiers().get("line"));
        for (var market :
                markets.lines(scope, main.change().marketId(), planned).values()) {
            // What the caller withdraws is not priced back on offer.
            if (withdrawn.contains(market.marketId()) || !priced.add(market.marketId())) {
                continue;
            }
            lines.add(new MarketChange(
                    market.marketId(),
                    market.revision(),
                    MarketChange.Strategy.DERIVED,
                    market.selectionKeys().stream()
                            .map(key -> new MarketChange.Odds(key, null))
                            .toList(),
                    prices.held(scope, wanted.profileId(), market.marketId()).version(),
                    main.config().modelId(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    main.change().marketId()));
        }
        return lines;
    }

    private boolean ofAnyFamily(Scope scope, UUID market, List<Main> mains) {
        var family = definitions.find(scope, market).flatMap(MarketDefinition::family);
        return family.isPresent()
                && mains.stream().anyMatch(main -> main.definition().family().equals(family));
    }
}
