package com.ebenyra.pricingengine.domain.service.services;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.core.entities.PriceVersion;
import com.ebenyra.pricingengine.domain.core.policies.Evaluator;
import com.ebenyra.pricingengine.domain.core.policies.MarketCoverage;
import com.ebenyra.pricingengine.domain.core.policies.Pricer;
import com.ebenyra.pricingengine.domain.core.policies.PricingPolicy;
import com.ebenyra.pricingengine.domain.core.policies.SelectionRoles;
import com.ebenyra.pricingengine.domain.core.valueobjects.Ladder;
import com.ebenyra.pricingengine.domain.core.valueobjects.Odds;
import com.ebenyra.pricingengine.domain.core.valueobjects.PricingRule;
import com.ebenyra.pricingengine.domain.core.valueobjects.Quote;
import com.ebenyra.pricingengine.domain.core.valueobjects.Rational;
import com.ebenyra.pricingengine.domain.core.valueobjects.Role;
import com.ebenyra.pricingengine.domain.core.valueobjects.Score;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.MarketRequest;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.SelectionInput;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices.Strategy;
import com.ebenyra.pricingengine.domain.service.dto.message.ModelSnapshot;
import com.ebenyra.pricingengine.domain.service.dto.message.PinnedMarket;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import com.ebenyra.pricingengine.domain.service.policies.PricingPermissions;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PolicyRepository;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PriceRepository;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PricingService;
import com.ebenyra.pricingengine.domain.service.ports.output.MarketDefinitions;
import com.ebenyra.pricingengine.domain.service.ports.output.ModelSnapshots;
import com.ebenyra.pricingengine.domain.service.ports.output.message.PriceFacts;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Calculates coherent price batches. The owners are read first, outside any transaction; then all batches, their
 * pointers, the command record and the facts are written in one transaction.
 */
public class PricingServiceImpl implements PricingService {

    /** The largest family of one calculation. */
    public static final int MAX_MARKETS = 50;

    private static final int MAX_SELECTIONS = 200;
    private static final Duration READ_DEADLINE = Duration.ofSeconds(30);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,160}");

    private final PriceRepository prices;
    private final PolicyRepository policies;
    private final MarketDefinitions markets;
    private final ModelSnapshots models;
    private final PriceFacts facts;
    private final UnitOfWork transaction;
    private final Clock clock;

    public PricingServiceImpl(
            PriceRepository prices,
            PolicyRepository policies,
            MarketDefinitions markets,
            ModelSnapshots models,
            PriceFacts facts,
            UnitOfWork transaction,
            Clock clock) {
        this.prices = prices;
        this.policies = policies;
        this.markets = markets;
        this.models = models;
        this.facts = facts;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** What the owners stated for one market and what it proposes, read and evaluated before writing. */
    private record Inputs(
            MarketRequest request,
            PinnedMarket market,
            PricingRule rule,
            String line,
            Set<String> unoriented,
            PriceVersion.Proposal proposal) {}

    @Override
    public Generation calculate(Actor caller, Scope scope, CalculatePrices command) {
        caller.require(PricingPermissions.CALCULATE);
        validate(command);
        String hash = hash(command);
        Optional<Generation> repeated = transaction.readOnly(() -> repeat(scope, command.idempotencyKey(), hash));
        if (repeated.isPresent()) {
            return repeated.get();
        }
        // The market being worked on, for the record of a refusal.
        UUID[] current = new UUID[1];
        try {
            PolicyView view = transaction.readOnly(() -> requirePolicy(scope, command.policyVersion()));
            Instant deadline = clock.instant().plus(READ_DEADLINE);
            Map<Integer, ModelSnapshot> snapshots = new HashMap<>();
            List<Inputs> inputs = new ArrayList<>();
            for (MarketRequest request : command.markets()) {
                current[0] = request.marketId();
                if (clock.instant().isAfter(deadline)) {
                    throw new Problem(ErrorKind.UNAVAILABLE, "OWNERS_TOO_SLOW", "The owners took too long", true);
                }
                inputs.add(read(scope, view, request, snapshots));
            }
            return transaction.call(() -> write(caller, scope, command, hash, inputs, current));
        } catch (Problem refused) {
            if (refused.kind() != ErrorKind.INVALID
                    && refused.kind() != ErrorKind.CONFLICT
                    && refused.kind() != ErrorKind.NOT_FOUND) {
                throw refused;
            }
            Optional<Generation> won;
            try {
                won = settle(caller, scope, command, hash, current[0], refused);
            } catch (RuntimeException notRecorded) {
                // A refusal that is not recorded is not final: a slower attempt of the key could still write.
                Problem open = notRecorded instanceof Problem problem
                        ? problem
                        : new Problem(ErrorKind.UNAVAILABLE, "REFUSAL_NOT_RECORDED", "Ask again", true);
                open.addSuppressed(refused);
                throw open;
            }
            if (won.isPresent()) {
                return won.get();
            }
            throw refused;
        }
    }

    /**
     * Ends the key with the refusal, in one transaction with its record. When another attempt of the key ended it first,
     * its outcome is the answer: the generation is returned, or its refusal is thrown.
     */
    private Optional<Generation> settle(
            Actor caller, Scope scope, CalculatePrices command, String hash, UUID market, Problem refused) {
        String key = command.idempotencyKey();
        UUID refusal =
                DerivedId.of("price-refusal", scope.tenantId(), scope.bookId(), key, hash, market, refused.code());
        return transaction.call(() -> {
            boolean claimed = prices.refuseKey(
                    scope,
                    key,
                    hash,
                    caller.name(),
                    command.reason(),
                    new PriceRepository.Refusal(refused.kind().name(), refused.code()));
            if (!claimed) {
                return repeat(scope, key, hash);
            }
            if (prices.refused(scope, refusal, key, market, caller.name(), refused.code())) {
                facts.rejected(scope, refusal, command.profileId(), key, market, refused.code());
            }
            return Optional.<Generation>empty();
        });
    }

    @Override
    public Generation generation(Actor caller, Scope scope, UUID generationId) {
        caller.require(PricingPermissions.READ);
        return transaction.readOnly(() -> prices.generation(scope, generationId).orElseThrow(Problem::notFound));
    }

    @Override
    public PriceBatch current(Actor caller, Scope scope, UUID profileId, UUID marketId) {
        caller.require(PricingPermissions.READ);
        return transaction.readOnly(
                () -> prices.current(scope, profileId, marketId).orElseThrow(Problem::notFound));
    }

    @Override
    public PriceBatch version(Actor caller, Scope scope, UUID profileId, UUID marketId, long version) {
        caller.require(PricingPermissions.READ);
        return transaction.readOnly(
                () -> prices.version(scope, profileId, marketId, version).orElseThrow(Problem::notFound));
    }

    @Override
    public List<PriceBatch> history(Actor caller, Scope scope, UUID profileId, UUID marketId, long after, int limit) {
        caller.require(PricingPermissions.READ);
        if (after < 0 || limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "The limit is between 1 and 100");
        }
        return transaction.readOnly(() -> prices.history(scope, profileId, marketId, after, limit));
    }

    private static void validate(CalculatePrices command) {
        if (command.profileId() == null
                || command.idempotencyKey() == null
                || !KEY.matcher(command.idempotencyKey()).matches()) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A profile and a well-formed idempotency key are required");
        }
        if (!text(command.reason(), 500)) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        if (command.policyVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The policy version that was seen is required");
        }
        if (command.markets().isEmpty() || command.markets().size() > MAX_MARKETS) {
            throw Problem.invalid("INVALID_REQUEST", "Between 1 and " + MAX_MARKETS + " markets are calculated");
        }
        Set<UUID> seen = new HashSet<>();
        for (MarketRequest market : command.markets()) {
            if (market.marketId() == null
                    || market.marketRevision() == null
                    || market.strategy() == null
                    || market.selections().isEmpty()
                    || market.selections().size() > MAX_SELECTIONS
                    || market.expectedVersion() == null
                    || market.expectedVersion() < 0
                    || market.selections().stream().anyMatch(selection -> selection.key() == null)
                    || !seen.add(market.marketId())) {
                throw Problem.invalid("INVALID_REQUEST", "A market states its revision, strategy and selections once");
            }
            if (market.source() != null && !text(market.source(), 200)) {
                throw Problem.invalid("INVALID_REQUEST", "A source has 1 to 200 printable characters");
            }
        }
        if (command.markets().stream()
                        .filter(market -> market.strategy() == Strategy.MODEL)
                        .map(market -> market.modelId() + "/" + market.modelVersion())
                        .distinct()
                        .count()
                > 1) {
            throw Problem.invalid("MIXED_MODELS", "One calculation uses one model version");
        }
    }

    private static boolean text(String value, int most) {
        return value != null
                && !value.isBlank()
                && value.length() <= most
                && value.chars().noneMatch(Character::isISOControl);
    }

    /** The semantic fields, each one length-prefixed; the order of selections does not matter. */
    private static String hash(CalculatePrices command) {
        List<Object> fields = new ArrayList<>(List.of(command.profileId(), command.reason(), command.policyVersion()));
        for (MarketRequest market : command.markets()) {
            fields.add(market.marketId());
            fields.add(market.marketRevision());
            fields.add(market.strategy());
            fields.add(market.expectedVersion());
            fields.add(market.modelId());
            fields.add(market.modelVersion());
            fields.add(market.source());
            fields.add(market.quotedAt());
            fields.add(market.quotedLine());
            fields.add(Boolean.TRUE.equals(market.redistribute()));
            fields.add(market.selections().size());
            market.selections().stream()
                    .sorted(Comparator.comparing(SelectionInput::key))
                    .forEach(selection -> {
                        fields.add(selection.key());
                        fields.add(selection.american());
                    });
        }
        return RequestHash.of(fields.toArray());
    }

    private Optional<Generation> repeat(Scope scope, String key, String hash) {
        return prices.recorded(scope, key).map(recorded -> {
            if (!recorded.requestHash().equals(hash)) {
                throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The command key was used with another payload");
            }
            if (recorded.refusal() != null) {
                throw new Problem(
                        ErrorKind.valueOf(recorded.refusal().kind()),
                        recorded.refusal().code(),
                        "The command was refused",
                        false);
            }
            return recorded.generation();
        });
    }

    private PolicyView requirePolicy(Scope scope, long seen) {
        PolicyView view = policies.current(scope)
                .orElseThrow(() -> Problem.conflict("NO_PRICING_POLICY", "The scope has no pricing policy"));
        if (view.version() != seen) {
            throw Problem.conflict("POLICY_CHANGED", "Another policy version is in force");
        }
        return view;
    }

    private Inputs read(Scope scope, PolicyView view, MarketRequest request, Map<Integer, ModelSnapshot> snapshots) {
        PinnedMarket market = markets.find(scope.tenantId(), scope.bookId(), request.marketId())
                .orElseThrow(Problem::notFound);
        if (!"DEFINED".equals(market.state())) {
            throw Problem.conflict("MARKET_NOT_DEFINED", "Only a defined market is priced");
        }
        if (market.revision() != request.marketRevision()) {
            throw Problem.conflict("MARKET_CHANGED", "The market has another revision");
        }
        Set<String> defined =
                market.selections().stream().map(PinnedMarket.Selection::key).collect(Collectors.toSet());
        Set<String> stated =
                request.selections().stream().map(SelectionInput::key).collect(Collectors.toSet());
        if (!defined.equals(stated) || defined.size() != request.selections().size()) {
            throw Problem.invalid("INCOMPLETE_BATCH", "A batch holds every selection of the market exactly once");
        }
        PolicyView.Mapping mapping = view.markets().stream()
                .filter(entry -> entry.templateId().equals(market.templateId())
                        && entry.templateRevision() == market.templateRevision())
                .findFirst()
                .orElseThrow(
                        () -> Problem.conflict("UNSUPPORTED_RULE", "The policy registers no rule for this template"));
        PricingRule rule = PricingRule.valueOf(mapping.rule());
        List<MarketCoverage.Condition> conditions = market.specifiers().stream()
                .map(specifier -> new MarketCoverage.Condition(specifier.name(), specifier.kind(), specifier.value()))
                .toList();
        MarketCoverage.Terms terms = MarketCoverage.terms(rule, conditions);
        if (request.strategy() != Strategy.MODEL && request.source() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A stated price names its source");
        }
        ModelSnapshot model = null;
        if (request.strategy() == Strategy.MODEL) {
            MarketCoverage.requireModelled(conditions, mapping.statisticCode());
            model = model(scope, request, market, mapping.statisticCode(), snapshots);
        }
        SelectionRoles.Sides sides = new SelectionRoles.Sides(
                model == null ? null : model.homeParticipantId(),
                model == null ? null : model.awayParticipantId(),
                terms.side());
        List<SelectionRoles.Member> members = market.selections().stream()
                .map(selection ->
                        new SelectionRoles.Member(selection.key(), selection.outcome(), selection.participantId()))
                .toList();
        Map<String, Role> roles = SelectionRoles.of(rule, members, sides);
        // A one-side change keeps the labels of the price it changes.
        Set<String> unoriented =
                request.strategy() == Strategy.MANUAL_ONE_SIDE ? Set.of() : SelectionRoles.unoriented(members, sides);
        return new Inputs(
                request, market, rule, terms.line(), unoriented, proposal(request, rule, terms, sides, roles, model));
    }

    private ModelSnapshot model(
            Scope scope,
            MarketRequest request,
            PinnedMarket market,
            String statistic,
            Map<Integer, ModelSnapshot> snapshots) {
        if (request.modelId() == null || request.modelVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A model price names its model version");
        }
        // One model version per calculation, so the pinned event revision tells the reads apart.
        ModelSnapshot model = snapshots.computeIfAbsent(
                market.eventRevision(),
                revision -> models.require(
                        scope.tenantId(), scope.bookId(), request.modelId(), request.modelVersion(), revision));
        if (!model.eventId().equals(market.eventId())
                || model.eventRevision() != market.eventRevision()
                || !model.periodCode().equals(market.periodCode())
                || !model.statisticCode().equals(statistic)) {
            throw Problem.conflict("COVERAGE_MISMATCH", "The model covers another event, period or statistic");
        }
        return model;
    }

    private static PriceVersion.Proposal proposal(
            MarketRequest request,
            PricingRule rule,
            MarketCoverage.Terms terms,
            SelectionRoles.Sides sides,
            Map<String, Role> roles,
            ModelSnapshot model) {
        return switch (request.strategy()) {
            case MODEL -> {
                if (request.selections().stream().anyMatch(selection -> selection.american() != null)) {
                    throw Problem.invalid("INVALID_REQUEST", "A model price takes no stated odds");
                }
                // The evaluator takes the line of the home side.
                Rational line = null;
                if (rule.lined()) {
                    line = Evaluator.line(terms.line());
                    line = SelectionRoles.namesAway(sides) ? Rational.ZERO.minus(line) : line;
                }
                Rational evaluated = line;
                List<Score> scores = model.scores().stream()
                        .map(score -> new Score(score.home(), score.away(), score.weight()))
                        .toList();
                yield new PriceVersion.Proposal.Modelled(
                        request.selections().stream()
                                .map(selection -> new Pricer.Side(
                                        selection.key(),
                                        roles.get(selection.key()),
                                        Evaluator.share(rule, roles.get(selection.key()), evaluated, scores)))
                                .toList(),
                        new PriceVersion.Basis(request.modelId(), request.modelVersion(), model.artifactHash()),
                        model.validUntil());
            }
            case REFERENCE -> {
                if (request.quotedAt() == null) {
                    throw Problem.invalid("INVALID_REQUEST", "A reference says when it was quoted");
                }
                yield new PriceVersion.Proposal.Reference(
                        stated(request.selections(), roles), request.quotedAt(), request.quotedLine());
            }
            case MANUAL -> new PriceVersion.Proposal.Manual(stated(request.selections(), roles));
            case MANUAL_ONE_SIDE -> {
                List<SelectionInput> changed = request.selections().stream()
                        .filter(selection -> selection.american() != null)
                        .toList();
                if (changed.size() != 1) {
                    throw Problem.invalid(
                            "INVALID_REQUEST", "A one-side change states the odds of exactly one selection");
                }
                yield new PriceVersion.Proposal.OneSide(
                        stated(changed, roles).getFirst(), Boolean.TRUE.equals(request.redistribute()));
            }
        };
    }

    private static List<Pricer.Stated> stated(List<SelectionInput> selections, Map<String, Role> roles) {
        return selections.stream()
                .map(selection -> new Pricer.Stated(
                        selection.key(), roles.get(selection.key()), Odds.american(selection.american())))
                .toList();
    }

    private Generation write(
            Actor caller, Scope scope, CalculatePrices command, String hash, List<Inputs> inputs, UUID[] current) {
        // Until a market is written, a refusal concerns the whole command.
        current[0] = null;
        PolicyView view = requirePolicy(scope, command.policyVersion());
        PricingPolicy policy = Policies.policy(view);
        Ladder ladder = Policies.ladder(view);
        UUID generation = UUID.randomUUID();
        // Microseconds, so that what is stored is what was answered.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!prices.record(scope, command.idempotencyKey(), hash, generation, caller.name(), command.reason())) {
            return repeat(scope, command.idempotencyKey(), hash).orElseThrow();
        }
        List<UUID> members =
                inputs.stream().map(input -> input.request().marketId()).toList();
        List<PriceBatch> batches = new ArrayList<>();
        // One lock order for every calculation, whatever order the caller listed the markets in.
        for (Inputs input : inputs.stream()
                .sorted(Comparator.comparing(entry -> entry.request().marketId()))
                .toList()) {
            current[0] = input.request().marketId();
            policy.requireAllowed(input.request().strategy().name(), input.line());
            PriceBatch batch = price(scope, command.profileId(), generation, now, view, policy, ladder, input);
            if (!prices.append(scope, batch, input.request().expectedVersion())) {
                throw Problem.conflict("VERSION_CONFLICT", "The market has another price version");
            }
            facts.calculated(scope, batch, members);
            batches.add(batch);
        }
        return new Generation(generation, batches);
    }

    private PriceBatch price(
            Scope scope,
            UUID profileId,
            UUID generation,
            Instant now,
            PolicyView view,
            PricingPolicy policy,
            Ladder ladder,
            Inputs input) {
        MarketRequest request = input.request();
        PinnedMarket market = input.market();
        PriceVersion current = prices.current(scope, profileId, request.marketId())
                .map(PricingServiceImpl::version)
                .orElse(null);
        PriceVersion next = PriceVersion.next(
                current, request.expectedVersion(), input.rule(), input.line(), input.proposal(), policy, ladder, now);
        PriceVersion.Basis basis = next.basis();
        Map<String, String> stated = new HashMap<>();
        request.selections().stream()
                .filter(selection -> selection.american() != null)
                .forEach(selection -> stated.put(selection.key(), selection.american()));
        return new PriceBatch(
                request.marketId(),
                profileId,
                next.version(),
                generation,
                input.rule().name(),
                request.strategy().name(),
                input.line(),
                next.quotes().stream()
                        .map(quote -> selection(quote, stated.get(quote.key()), input.unoriented()))
                        .toList(),
                Pricer.margin(input.rule(), next.quotes())
                        .decimal(6, RoundingMode.HALF_EVEN)
                        .toPlainString(),
                view.version(),
                ladder.version(),
                market.revision(),
                market.eventId(),
                market.eventRevision(),
                basis == null ? null : basis.modelId(),
                basis == null ? null : basis.modelVersion(),
                basis == null ? null : basis.artifactHash(),
                request.source(),
                request.quotedAt(),
                now,
                next.validUntil(),
                next.referencedAt());
    }

    private static PriceVersion version(PriceBatch batch) {
        return new PriceVersion(
                batch.version(),
                PricingRule.valueOf(batch.rule()),
                batch.selections().stream()
                        .map(selection -> new Quote(
                                selection.key(),
                                selection.role() == null ? null : Role.valueOf(selection.role()),
                                new Odds(Rational.parse(selection.net())),
                                null))
                        .toList(),
                batch.validUntil(),
                batch.modelId() == null
                        ? null
                        : new PriceVersion.Basis(batch.modelId(), batch.modelVersion(), batch.artifactHash()),
                // A reference stored before the origin was kept rests on its own quote.
                batch.referencedAt() == null && Strategy.REFERENCE.name().equals(batch.strategy())
                        ? batch.quotedAt()
                        : batch.referencedAt());
    }

    private static PriceBatch.Selection selection(Quote quote, String stated, Set<String> unoriented) {
        return new PriceBatch.Selection(
                quote.key(),
                quote.role() == null || unoriented.contains(quote.key())
                        ? null
                        : quote.role().name(),
                quote.price().net().toString(),
                quote.price().americanText(),
                quote.price().decimalText(),
                quote.fairShare() == null ? null : quote.fairShare().toString(),
                stated);
    }
}
