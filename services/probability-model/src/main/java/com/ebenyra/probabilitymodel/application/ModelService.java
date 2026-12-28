package com.ebenyra.probabilitymodel.application;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.probabilitymodel.application.port.ModelFacts;
import com.ebenyra.probabilitymodel.application.port.ModelStore;
import com.ebenyra.probabilitymodel.domain.Coverage;
import com.ebenyra.probabilitymodel.domain.Distribution;
import com.ebenyra.probabilitymodel.domain.Model;
import com.ebenyra.probabilitymodel.domain.ModelVersion;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Versioned synthetic models and their approval. Every change is one local transaction. */
public class ModelService {

    private final ModelStore store;
    private final ModelFacts facts;
    private final IdempotentCommands commands;
    private final UnitOfWork transaction;
    private final Clock clock;

    public ModelService(
            ModelStore store, ModelFacts facts, IdempotentCommands commands, UnitOfWork transaction, Clock clock) {
        this.store = store;
        this.facts = facts;
        this.commands = commands;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Who asks for a change, why, and the key that makes a repeat harmless. */
    public record Command(Scope scope, String actor, String idempotencyKey, String reason) {
        public Command {
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
        }
    }

    /** What a command answers: identifiers and state, never a copy of the scenarios. */
    public record Receipt(
            UUID modelId, int version, UUID versionId, String state, long revision, String artifactHash) {}

    public enum Step {
        VALIDATE,
        APPROVE,
        RETIRE
    }

    public record History(List<ModelStore.Entry> entries) {
        public History {
            entries = List.copyOf(entries);
        }
    }

    public Receipt create(Command command, String name) {
        String hash = RequestHash.of("create", name, command.reason());
        return apply(command, hash, () -> {
            Model model = new Model(UUID.randomUUID(), name, 0);
            store.insert(command.scope(), model, command.actor());
            return new Receipt(model.id(), 0, null, null, 0, null);
        });
    }

    public Receipt addVersion(
            Command command,
            UUID modelId,
            int expectedLatestVersion,
            Coverage coverage,
            Distribution distribution,
            String assumptions,
            String source) {
        String hash = RequestHash.of(
                "version",
                modelId,
                expectedLatestVersion,
                distribution.hash(coverage),
                assumptions,
                source,
                command.reason());
        return apply(command, hash, () -> {
            Model model = store.lock(command.scope(), modelId).orElseThrow(Problem::notFound);
            if (model.latestVersion() != expectedLatestVersion) {
                throw Problem.conflict("VERSION_CONFLICT", "The model has another latest version");
            }
            ModelVersion version = ModelVersion.draft(
                    UUID.randomUUID(), modelId, model.latestVersion() + 1, coverage, distribution, assumptions, source);
            store.advance(command.scope(), new Model(model.id(), model.name(), version.number()));
            store.insert(command.scope(), version);
            store.record(version, "CREATE", command.actor(), command.reason());
            return receipt(version);
        });
    }

    public Receipt move(Command command, UUID modelId, int number, long expectedRevision, Step step) {
        String hash = RequestHash.of(step, modelId, number, expectedRevision, command.reason());
        return apply(command, hash, () -> {
            ModelVersion current = store.lock(command.scope(), modelId, number).orElseThrow(Problem::notFound);
            if (current.revision() != expectedRevision) {
                throw Problem.conflict("REVISION_CONFLICT", "The version has another revision");
            }
            ModelVersion next = switch (step) {
                case VALIDATE -> current.validated(clock.instant());
                case APPROVE -> current.approved(clock.instant());
                case RETIRE -> current.retired();
            };
            store.move(command.scope(), next);
            store.record(next, step.name(), command.actor(), command.reason());
            if (step == Step.APPROVE) {
                facts.approved(command.scope(), next);
            } else if (step == Step.RETIRE) {
                facts.retired(command.scope(), next);
            }
            return receipt(next);
        });
    }

    public ModelVersion get(Scope scope, UUID modelId, int number) {
        return transaction.readOnly(() -> required(scope, modelId, number));
    }

    /** The probabilities of an approved, current version for the event revision that the caller pinned. */
    public ModelVersion snapshot(Scope scope, UUID modelId, int number, long eventRevision) {
        ModelVersion version = get(scope, modelId, number);
        version.requireUsable(eventRevision, now());
        return version;
    }

    /** The newest approved version that may be used for the revision of the event; fails closed when there is none. */
    public ModelVersion covering(Scope scope, UUID modelId, long eventRevision) {
        Instant now = now();
        return transaction.readOnly(() -> store.approved(scope, modelId).stream()
                .map(number -> required(scope, modelId, number))
                .filter(version -> version.covers(eventRevision, now))
                .findFirst()
                .orElseThrow(() -> Problem.conflict(
                        "COVERAGE_MISMATCH", "No approved version covers this revision of the event")));
    }

    public History history(Scope scope, UUID modelId, int number, long afterRevision, int limit) {
        if (afterRevision < 0 || limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "The limit is between 1 and 100");
        }
        return transaction.readOnly(
                () -> new History(store.history(required(scope, modelId, number).id(), afterRevision, limit)));
    }

    private Instant now() {
        return clock.instant();
    }

    private ModelVersion required(Scope scope, UUID modelId, int number) {
        return store.find(scope, modelId, number).orElseThrow(Problem::notFound);
    }

    private Receipt apply(Command command, String hash, java.util.function.Supplier<Receipt> effect) {
        return transaction.call(
                () -> commands.execute(command.scope(), command.idempotencyKey(), hash, Receipt.class, effect));
    }

    private static Receipt receipt(ModelVersion version) {
        return new Receipt(
                version.modelId(),
                version.number(),
                version.id(),
                version.state().name(),
                version.revision(),
                version.artifactHash());
    }
}
