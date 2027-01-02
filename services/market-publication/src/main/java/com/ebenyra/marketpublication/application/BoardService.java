package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Supplier;

/** The board commands of a book. The event owner is read outside any transaction. */
public class BoardService {

    private final BoardStore store;
    private final BoardFacts facts;
    private final Fixtures fixtures;
    private final IdempotentCommands commands;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;
    private final PublicationFence fence;

    public BoardService(
            BoardStore store,
            BoardFacts facts,
            Fixtures fixtures,
            IdempotentCommands commands,
            UnitOfWork transaction,
            Clock clock,
            Duration maxAuthorityAge,
            PublicationFence fence) {
        this.fence = fence;
        this.store = store;
        this.facts = facts;
        this.fixtures = fixtures;
        this.commands = commands;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    /** @param expectedRevision the board revision that the caller saw; taking off does not need it */
    public record Command(
            Scope scope,
            UUID eventId,
            EventBoard.Intent intent,
            Long expectedRevision,
            String actor,
            String idempotencyKey,
            String reason,
            Attribution by) {
        public Command {
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
            if (intent == null || intent == EventBoard.Intent.ON_BOARD && expectedRevision == null) {
                throw Problem.invalid("INVALID_REQUEST", "Putting an event on names the revision that was seen");
            }
        }
    }

    public record Receipt(UUID eventId, String intent, long revision, String sportingStatus) {}

    /** The intent and what it amounts to now. */
    public record View(
            UUID eventId,
            EventBoard.Intent intent,
            long revision,
            String sportingStatus,
            EventBoard.Visibility visibility,
            Instant authorityUntil,
            int eventRevision) {}

    public Receipt set(Command command) {
        String hash = Hashes.of(
                command.by(), command.eventId(), command.intent(), command.expectedRevision(), command.reason());
        if (command.intent() == EventBoard.Intent.OFF_BOARD) {
            return apply(
                    command,
                    hash,
                    () -> changed(
                            command,
                            store.lock(command.scope(), command.eventId()).takeOff()));
        }
        Scope scope = command.scope();
        if (transaction.readOnly(() -> store.answered(scope, command.idempotencyKey()))) {
            return apply(command, hash, () -> {
                throw new IllegalStateException("A committed command does not run again");
            });
        }
        if (transaction.readOnly(() -> store.quarantined(command.eventId()))) {
            throw Problem.conflict("EVENT_QUARANTINED", "The event owner stated contradicting facts");
        }
        Instant asked = now();
        EventBoard.Sporting sporting = fixtures.find(scope.tenantId(), scope.bookId(), command.eventId())
                .orElseThrow(Problem::notFound);
        // What the owner stated is kept even when it refuses the command.
        transaction.run(() -> BoardObservation.record(
                store, facts, scope, command.eventId(), sporting, asked, command.actor(), maxAuthorityAge, false));
        return apply(command, hash, () -> {
            // Putting on is fenced; taking off never is. Before the board is locked.
            fence.requireOpen(scope);
            return changed(
                    command,
                    BoardObservation.record(
                                    store,
                                    facts,
                                    scope,
                                    command.eventId(),
                                    sporting,
                                    asked,
                                    command.actor(),
                                    maxAuthorityAge,
                                    true)
                            .putOn(command.expectedRevision()));
        });
    }

    public View view(Scope scope, UUID eventId) {
        EventBoard board = transaction.readOnly(() -> store.find(scope, eventId).orElseGet(EventBoard::initial));
        return new View(
                eventId,
                board.intent(),
                board.revision(),
                board.sportingStatus(),
                board.visibility(clock.instant(), maxAuthorityAge),
                board.observedAt() == null ? null : board.observedAt().plus(maxAuthorityAge),
                board.ownerRevision());
    }

    private Receipt changed(Command command, EventBoard board) {
        if (command.intent() == EventBoard.Intent.ON_BOARD && store.quarantined(command.eventId())) {
            throw Problem.conflict("EVENT_QUARANTINED", "The event owner stated contradicting facts");
        }
        store.save(command.scope(), command.eventId(), board);
        store.record(command.scope(), command.eventId(), board, command.actor(), command.reason(), command.by());
        facts.changed(command.scope(), command.eventId(), board);
        return new Receipt(command.eventId(), board.intent().name(), board.revision(), board.sportingStatus());
    }

    private Receipt apply(Command command, String hash, Supplier<Receipt> effect) {
        return transaction.call(
                () -> commands.execute(command.scope(), command.idempotencyKey(), hash, Receipt.class, effect));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
