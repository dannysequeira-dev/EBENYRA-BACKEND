package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.InstructionFacts;
import com.ebenyra.tradingoperations.application.port.InstructionStore;
import com.ebenyra.tradingoperations.application.port.Pricing;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Records a trader's instruction, asks the pricing owner outside any transaction and records the decision. While the
 * outcome is unknown the instruction stays RECEIVED, and repeating it with the same key asks again under the same
 * pricing key.
 */
public class InstructionService {

    private final InstructionStore store;
    private final InstructionFacts facts;
    private final Pricing pricing;
    private final UnitOfWork transaction;
    private final Clock clock;

    public InstructionService(
            InstructionStore store, InstructionFacts facts, Pricing pricing, UnitOfWork transaction, Clock clock) {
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
            List<MarketChange> markets) {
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

    public Instruction instruct(Command command) {
        Instruction wanted = Instruction.received(
                UUID.randomUUID(),
                command.idempotencyKey(),
                command.profileId(),
                command.type(),
                command.actor(),
                command.reason(),
                command.policyVersion(),
                command.markets(),
                now());
        Instruction current = transaction.call(() -> {
            if (store.insert(command.scope(), wanted)) {
                return wanted;
            }
            Instruction known =
                    store.byKey(command.scope(), command.idempotencyKey()).orElseThrow(Problem::notFound);
            if (!known.requestHash().equals(wanted.requestHash())) {
                throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The key was used for another instruction");
            }
            return known;
        });
        return current.state() == Instruction.State.RECEIVED
                ? calculate(command.scope(), current, command.actor())
                : current;
    }

    public Instruction get(Scope scope, UUID id) {
        return transaction.readOnly(() -> store.byId(scope, id).orElseThrow(Problem::notFound));
    }

    public History history(Scope scope, UUID marketId, UUID after, int limit) {
        if (limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "The limit is between 1 and 100");
        }
        return transaction.readOnly(() -> {
            if (after != null && store.byId(scope, after).isEmpty()) {
                throw Problem.invalid("INVALID_REQUEST", "The instruction to continue after is unknown");
            }
            return new History(store.history(scope, marketId, after, limit));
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
        return transaction.call(() -> {
            if (!store.decide(scope, decided, actor)) {
                Instruction first = store.byId(scope, decided.id()).orElseThrow(Problem::notFound);
                if (first.state() != decided.state()) {
                    throw new IllegalStateException("The pricing owner gave two outcomes for one instruction");
                }
                return first;
            }
            facts.decided(scope, decided);
            return decided;
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
