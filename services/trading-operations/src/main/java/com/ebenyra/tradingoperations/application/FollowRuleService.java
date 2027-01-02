package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.LineProfileStore;
import com.ebenyra.tradingoperations.application.port.MarketDefinitions;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Versions the rules by which a profile follows a source. */
public class FollowRuleService {

    private static final int MAX_RULES_PER_BOOK = 100;
    private static final int SHOWN_SKIPS = 20;

    private final FollowStore follows;
    private final MarketDefinitions definitions;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration longest;
    private final LineProfileStore profiles;
    private final ResponsibilityStore responsibilities;

    public FollowRuleService(
            FollowStore follows,
            MarketDefinitions definitions,
            UnitOfWork transaction,
            Clock clock,
            Duration longest,
            LineProfileStore profiles,
            ResponsibilityStore responsibilities) {
        this.responsibilities = responsibilities;
        this.profiles = profiles;
        this.follows = follows;
        this.definitions = definitions;
        this.transaction = transaction;
        this.clock = clock;
        this.longest = longest;
    }

    public record Command(
            Scope scope,
            String actor,
            UUID profileId,
            UUID eventId,
            long expectedVersion,
            boolean active,
            FollowRule.Source source,
            List<FollowRule.Controlled> markets,
            Long policyVersion,
            Long durationSeconds,
            String reason,
            Attribution originator) {
        /** A command of a workload, which no person is behind. */
        public Command(
                Scope scope,
                String actor,
                UUID profileId,
                UUID eventId,
                long expectedVersion,
                boolean active,
                FollowRule.Source source,
                List<FollowRule.Controlled> markets,
                Long policyVersion,
                Long durationSeconds,
                String reason) {
            this(
                    scope,
                    actor,
                    profileId,
                    eventId,
                    expectedVersion,
                    active,
                    source,
                    markets,
                    policyVersion,
                    durationSeconds,
                    reason,
                    null);
        }

        public Command {
            markets = markets == null ? List.of() : List.copyOf(markets);
        }
    }

    public record View(FollowRule rule, List<FollowStore.Skip> skipped) {
        public View {
            skipped = List.copyOf(skipped);
        }
    }

    public View current(Scope scope, UUID profileId, UUID eventId) {
        return transaction.readOnly(() -> new View(
                follows.rule(scope, profileId, eventId).orElseThrow(Problem::notFound),
                follows.skips(scope, profileId, eventId, SHOWN_SKIPS)));
    }

    public FollowRule set(Command command) {
        FollowRule wanted = wanted(command);
        if (wanted.active()) {
            requireDefined(command.scope(), wanted);
        }
        return transaction.call(() -> {
            follows.orderRuleChanges(command.scope().tenantId());
            var latest = follows.rule(command.scope(), command.profileId(), command.eventId());
            long version = latest.map(FollowRule::version).orElse(0L);
            if (version != command.expectedVersion()) {
                throw Problem.conflict("STALE_VERSION", "The rule is at version " + version);
            }
            if (wanted.active()) {
                LineProfileService.requireActive(profiles, command.scope(), wanted.profileId());
                requireRoom(command.scope(), wanted, latest.orElse(null));
            }
            follows.add(command.scope(), wanted, command.originator());
            responsible(
                    command.scope(),
                    Work.rule(wanted.profileId(), wanted.eventId(), wanted.version()),
                    command.originator(),
                    wanted.reason(),
                    wanted.recordedAt());
            return wanted;
        });
    }

    private FollowRule wanted(Command command) {
        String reason = command.reason();
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        Long seconds = command.durationSeconds();
        if (command.profileId() == null
                || command.eventId() == null
                || command.policyVersion() == null
                || command.active() && (seconds == null || seconds < 1 || seconds > longest.toSeconds())) {
            throw Problem.invalid(
                    "INVALID_RULE",
                    "A rule names profile, event and policy version, and lasts at most " + longest.toSeconds() + " s");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        FollowRule rule = new FollowRule(
                command.profileId(),
                command.eventId(),
                command.expectedVersion() + 1,
                command.active(),
                command.source(),
                command.markets(),
                command.policyVersion(),
                command.actor(),
                reason,
                command.active() ? now.plusSeconds(seconds) : now,
                now);
        if (rule.active()) {
            rule.requireWellFormed();
        }
        return rule;
    }

    /** Every market exists at its revision on the event, and a followed market means the same as the one following. */
    private void requireDefined(Scope scope, FollowRule rule) {
        var source = rule.source();
        Map<String, Integer> controlled = new HashMap<>();
        Set<String> moving = new HashSet<>();
        for (var market : rule.markets()) {
            defined(scope, market.marketId(), rule.eventId()).family().ifPresent(family -> {
                controlled.merge(family, 1, Integer::sum);
                if (market.following()) {
                    moving.add(family);
                }
            });
        }
        // A family whose line moves has one market in the rule: the lines around it are not named.
        if (moving.stream().anyMatch(family -> controlled.get(family) > 1)) {
            throw Problem.invalid("INVALID_RULE", "A family whose line is followed is named once");
        }
        for (var market : rule.markets()) {
            MarketDefinition target = defined(scope, market.marketId(), rule.eventId());
            if (target.revision() != market.marketRevision()) {
                throw Problem.conflict("MARKET_CHANGED", "A market is not at the named revision");
            }
            if (market.following() && target.family().isEmpty()) {
                throw Problem.invalid("INVALID_RULE", "Only a market with a line is followed to other lines");
            }
            if (market.sourceMarketId() == null) {
                continue;
            }
            MarketDefinition followed =
                    defined(new Scope(scope.tenantId(), source.bookId()), market.sourceMarketId(), source.eventId());
            if (!followed.templateId().equals(target.templateId())
                    || !followed.periodCode().equals(target.periodCode())
                    || !followed.specifiers().equals(target.specifiers())) {
                throw Problem.conflict("MARKET_MISMATCH", "A followed market is not the same proposition");
            }
        }
    }

    private MarketDefinition defined(Scope scope, UUID marketId, UUID eventId) {
        MarketDefinition definition = definitions.find(scope, marketId).orElseThrow(Problem::notFound);
        if (!"DEFINED".equals(definition.state()) || !definition.eventId().equals(eventId)) {
            throw Problem.conflict("MARKET_CHANGED", "A market is not defined for the event");
        }
        return definition;
    }

    /**
     * A followed profile does not itself follow a book, and a followed one cannot start to: there are no chains and so
     * no cycles.
     */
    private void requireRoom(Scope scope, FollowRule rule, FollowRule previous) {
        Instant now = rule.recordedAt();
        if ((previous == null || !previous.follows(now)) && follows.count(scope, now) >= MAX_RULES_PER_BOOK) {
            throw Problem.conflict("TOO_MANY_RULES", "A book has at most " + MAX_RULES_PER_BOOK + " rules");
        }
        var source = rule.source();
        if (source.kind() != FollowRule.Kind.BOOK) {
            return;
        }
        Scope followed = new Scope(scope.tenantId(), source.bookId());
        if (followed.equals(scope)
                        && source.profileId().equals(rule.profileId())
                        && source.eventId().equals(rule.eventId())
                || follows.followsBook(followed, source.profileId(), source.eventId(), now)
                || follows.followed(scope, rule.profileId(), rule.eventId(), now)) {
            throw Problem.conflict("FOLLOW_CYCLE", "A followed profile may not itself follow a book");
        }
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
