package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.RecalculationReads;
import com.ebenyra.tradingoperations.application.port.SuspensionStore;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Suspension;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Restates the main lines on offer for an event and profile when the pricing policy, the covering model version or a
 * family configuration behind them has changed. A typed or quoted main line is carried over with its expiry, so
 * nothing old is made new; what only a trader can state again is left to lapse.
 */
public class FamilyRecalculationService {

    private static final Logger LOG = LoggerFactory.getLogger(FamilyRecalculationService.class);
    private static final String ACTOR = "trading-operations:recalculation";

    private final InstructionService instructions;
    private final InstructionStore store;
    private final FamilyStore families;
    private final RecalculationReads reads;
    private final MarketDefinitions definitions;
    private final SuspensionStore suspensions;
    private final UnitOfWork transaction;
    private final BiPredicate<String, List<Scope>> authorized;
    private final int perPass;
    private int next;

    public FamilyRecalculationService(
            InstructionService instructions,
            InstructionStore store,
            FamilyStore families,
            RecalculationReads reads,
            MarketDefinitions definitions,
            SuspensionStore suspensions,
            UnitOfWork transaction,
            BiPredicate<String, List<Scope>> authorized,
            int perPass) {
        this.instructions = instructions;
        this.store = store;
        this.families = families;
        this.reads = reads;
        this.definitions = definitions;
        this.suspensions = suspensions;
        this.transaction = transaction;
        this.authorized = authorized;
        this.perPass = perPass;
    }

    /** One bounded pass; a later one goes on where this one stopped. */
    public synchronized void recalculate() {
        int from = next;
        List<FamilyStore.Target> targets = transaction.readOnly(() -> families.targets(from, perPass));
        next = targets.size() < perPass ? 0 : next + targets.size();
        for (var target : targets) {
            try {
                recalculate(target);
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
    }

    private record Member(
            UUID marketId, MarketDefinition definition, RecalculationReads.Price price, FamilyConfig config) {}

    private void recalculate(FamilyStore.Target target) {
        Scope scope = target.scope();
        Optional<Instruction> last =
                transaction.readOnly(() -> store.lastApplied(scope, target.profileId(), target.eventId()));
        if (last.isEmpty()) {
            LOG.debug("Nothing of event {} was applied yet", target.eventId());
            return;
        }
        List<UUID> memberIds = transaction.call(
                () -> store.control(scope, target.profileId(), target.eventId()).members());
        List<Member> members = new ArrayList<>();
        List<UUID> withdrawn = new ArrayList<>();
        for (UUID id : memberIds) {
            var definition = definitions.find(scope, id).filter(found -> "DEFINED".equals(found.state()));
            if (definition.isEmpty()) {
                withdrawn.add(id);
                continue;
            }
            var price = reads.price(scope, target.profileId(), id);
            if (price.isPresent()) {
                members.add(new Member(id, definition.get(), price.get(), config(target, definition.get())));
            }
        }
        if (members.stream().allMatch(member -> member.config() == null)) {
            return;
        }
        long policy = reads.policyVersion(scope);
        var board = reads.board(scope, target.eventId());
        Map<UUID, Optional<Integer>> covering = new HashMap<>();
        boolean stale = members.stream()
                .anyMatch(member -> stale(scope, member, last.get().receivedAt(), policy, board, covering));
        if (!stale) {
            return;
        }
        for (Member member : members) {
            // Automatic work acts with the authority of whoever configured the family, for as long as they have it.
            if (member.config() != null && !authorized.test(member.config().actor(), List.of(scope))) {
                LOG.warn("The author of a family of event {} may no longer publish", target.eventId());
                return;
            }
        }
        command(target, members, withdrawn, policy, board, covering).ifPresent(command -> {
            if (transaction
                    .readOnly(() -> store.byKey(scope, command.idempotencyKey()))
                    .isEmpty()) {
                var done = instructions.recalculate(command);
                LOG.info("Recalculation of event {} is {} {}", target.eventId(), done.state(), done.refusalCode());
            }
        });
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

    private boolean stale(
            Scope scope,
            Member member,
            Instant appliedAt,
            long policy,
            RecalculationReads.Board board,
            Map<UUID, Optional<Integer>> covering) {
        var price = member.price();
        var config = member.config();
        // Both times are this service's own.
        if (price.policyVersion() != policy
                || config != null && config.recordedAt().isAfter(appliedAt)) {
            return true;
        }
        if (price.modelId() == null || !price.derived() && !"MODEL".equals(price.strategy())) {
            return false;
        }
        Optional<Integer> version = covering(scope, price.modelId(), board, covering);
        // Without a covering version there is nothing to recalculate with; the offer lapses by itself.
        return version.filter(found -> !found.equals(price.modelVersion())
                        || price.pricedEventRevision() == null
                        || price.pricedEventRevision() != board.eventRevision())
                .isPresent();
    }

    private Optional<Integer> covering(
            Scope scope, UUID model, RecalculationReads.Board board, Map<UUID, Optional<Integer>> known) {
        return known.computeIfAbsent(model, id -> reads.covering(scope, id, board.eventRevision()));
    }

    /** The main lines as they are restated; empty when one of them cannot be restated honestly. */
    private Optional<InstructionService.Command> command(
            FamilyStore.Target target,
            List<Member> members,
            List<UUID> withdrawn,
            long policy,
            RecalculationReads.Board board,
            Map<UUID, Optional<Integer>> covering) {
        Scope scope = target.scope();
        List<MarketChange> changes = new ArrayList<>();
        List<Object> basis = new ArrayList<>(
                List.of(target.profileId(), target.eventId(), policy, board.revision(), board.eventRevision()));
        for (Member member : members) {
            var price = member.price();
            basis.add(member.marketId());
            basis.add(price.version());
            basis.add(member.config() == null ? 0 : member.config().version());
            basis.add(suspensions
                    .find(scope, target.profileId(), member.marketId())
                    .map(Suspension::version)
                    .orElse(0L));
            if (price.modelId() != null) {
                basis.add(covering(scope, price.modelId(), board, covering).orElse(0));
            }
            if (price.derived()) {
                continue;
            }
            List<MarketChange.Odds> selections = price.selections();
            UUID model = null;
            Integer version = null;
            MarketChange.Strategy strategy;
            if ("MODEL".equals(price.strategy())) {
                strategy = MarketChange.Strategy.MODEL;
                selections = selections.stream()
                        .map(odds -> new MarketChange.Odds(odds.key(), null))
                        .toList();
                model = price.modelId();
                version = covering(scope, model, board, covering).orElse(null);
                if (version == null) {
                    return Optional.empty();
                }
            } else if (price.policyVersion() == policy) {
                // Carried over, so that it is no newer than it was and expires when it would have.
                strategy = MarketChange.Strategy.CARRIED;
                selections = selections.stream()
                        .map(odds -> new MarketChange.Odds(odds.key(), null))
                        .toList();
            } else if ("REFERENCE".equals(price.strategy()) && price.referencedAt() != null) {
                // A quote states when it was made, so under another policy it is no younger than it is.
                strategy = MarketChange.Strategy.REFERENCE;
            } else {
                LOG.info("Event {} has a price that only its trader can state again", target.eventId());
                return Optional.empty();
            }
            boolean quoted = strategy == MarketChange.Strategy.REFERENCE;
            changes.add(new MarketChange(
                    member.marketId(),
                    member.definition().revision(),
                    strategy,
                    selections,
                    price.version(),
                    model,
                    version,
                    quoted ? price.source() : null,
                    quoted ? price.referencedAt() : null,
                    quoted ? member.definition().specifiers().get("line") : null,
                    null,
                    null));
        }
        if (changes.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new InstructionService.Command(
                scope,
                ACTOR,
                "recalculation-" + RequestHash.of(basis.toArray()),
                "what a family rests on changed",
                target.profileId(),
                Instruction.Type.RECALCULATION,
                policy,
                changes,
                new Instruction.Publication(target.eventId(), board.revision(), withdrawn, null)));
    }
}
