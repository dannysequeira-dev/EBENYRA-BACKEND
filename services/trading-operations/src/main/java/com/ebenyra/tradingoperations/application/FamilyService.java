package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Versions what a trader configures for the alternate lines of a family. */
public class FamilyService {

    private final FamilyStore families;
    private final MarketDefinitions definitions;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final LineProfileStore profiles;
    private final ResponsibilityStore responsibilities;

    public FamilyService(
            FamilyStore families,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            Clock clock,
            LineProfileStore profiles,
            ResponsibilityStore responsibilities) {
        this.responsibilities = responsibilities;
        this.profiles = profiles;
        this.families = families;
        this.definitions = definitions;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** @param marketId any market of the family */
    public record Command(
            Scope scope,
            String actor,
            UUID profileId,
            UUID marketId,
            long expectedVersion,
            boolean enabled,
            int above,
            int below,
            String increment,
            String minLine,
            String maxLine,
            UUID modelId,
            String reason,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                UUID profileId,
                UUID marketId,
                long expectedVersion,
                boolean enabled,
                int above,
                int below,
                String increment,
                String minLine,
                String maxLine,
                UUID modelId,
                String reason) {
            this(
                    scope,
                    actor,
                    profileId,
                    marketId,
                    expectedVersion,
                    enabled,
                    above,
                    below,
                    increment,
                    minLine,
                    maxLine,
                    modelId,
                    reason,
                    null);
        }
    }

    public FamilyConfig current(Scope scope, UUID profileId, UUID marketId) {
        MarketDefinition market = lined(scope, marketId);
        return transaction.readOnly(() -> latest(scope, profileId, market).orElseThrow(Problem::notFound));
    }

    public FamilyConfig set(Command command) {
        String reason = command.reason();
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        if (command.profileId() == null || command.marketId() == null) {
            throw Problem.invalid("INVALID_FAMILY", "A family is named by a profile and a market of it");
        }
        MarketDefinition market = lined(command.scope(), command.marketId());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        FamilyConfig next = new FamilyConfig(
                command.profileId(),
                market.eventId(),
                market.templateId(),
                market.periodCode(),
                FamilyConfig.conditionsOf(market.specifiers()),
                command.expectedVersion() + 1,
                command.enabled(),
                command.above(),
                command.below(),
                command.increment(),
                command.minLine(),
                command.maxLine(),
                command.modelId(),
                command.actor(),
                reason,
                now);
        next.requireWellFormed();
        return transaction.call(() -> {
            // Disabling withdraws prices and is always possible.
            if (command.enabled()) {
                LineProfileService.requireActive(profiles, command.scope(), command.profileId());
            }
            long version = latest(command.scope(), command.profileId(), market)
                    .map(FamilyConfig::version)
                    .orElse(0L);
            if (version != command.expectedVersion() || !families.add(command.scope(), next, command.originator())) {
                throw Problem.conflict("STALE_VERSION", "The family is at another version than the expected one");
            }
            responsible(command.scope(), Work.family(next), command.originator(), reason, now);
            return next;
        });
    }

    private java.util.Optional<FamilyConfig> latest(Scope scope, UUID profileId, MarketDefinition market) {
        return families.latest(
                scope,
                profileId,
                market.eventId(),
                market.templateId(),
                market.periodCode(),
                FamilyConfig.conditionsOf(market.specifiers()));
    }

    private MarketDefinition lined(Scope scope, UUID marketId) {
        MarketDefinition market = definitions.find(scope, marketId).orElseThrow(Problem::notFound);
        if (!"DEFINED".equals(market.state()) || market.specifiers().get("line") == null) {
            throw Problem.conflict("INVALID_FAMILY", "Only a defined market with a line belongs to a family");
        }
        return market;
    }

    /** The writer of a version is responsible for it until somebody takes it over. */
    private void responsible(Scope scope, Work work, Attribution writer, String reason, Instant now) {
        if (writer != null) {
            responsibilities.claim(
                    scope,
                    work,
                    new ResponsibilityStore.Entry(1, writer.subject(), writer.decisionId(), null, null, reason, now));
        }
    }
}
