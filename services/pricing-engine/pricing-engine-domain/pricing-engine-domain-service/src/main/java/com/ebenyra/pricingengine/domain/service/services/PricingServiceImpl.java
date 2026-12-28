package com.ebenyra.pricingengine.domain.service.services;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.core.entities.PriceVersion;
import com.ebenyra.pricingengine.domain.core.policies.Calibration;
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
import com.ebenyra.pricingengine.domain.service.ports.output.Fixtures;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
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
    private final Fixtures fixtures;
    private final PriceFacts facts;
    private final UnitOfWork transaction;
    private final Clock clock;

    public PricingServiceImpl(
            PriceRepository prices,
            PolicyRepository policies,
            MarketDefinitions markets,
            ModelSnapshots models,
            Fixtures fixtures,
            PriceFacts facts,
            UnitOfWork transaction,
            Clock clock) {
        this.prices = prices;
        this.policies = policies;
        this.markets = markets;
        this.models = models;
        this.fixtures = fixtures;
        this.facts = facts;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** What the owners stated for one market and what it proposes, read and evaluated before writing. */
    record Inputs(
            MarketRequest request,
            PinnedMarket market,
            PricingRule rule,
            String line,
            Set<String> unoriented,
            PriceVersion.Proposal proposal,
            UUID side,
            ModelSnapshot model,
            PriceBatch.Calibrated calibrated,
            Rational homeLine,
            String higherKey,
            int pricedEventRevision) {

        Inputs derived(PriceVersion.Proposal priced, PriceBatch.Calibrated from, Rational at, String key) {
            return new Inputs(
                    request, market, rule, line, unoriented, priced, side, model, from, at, key, pricedEventRevision);
        }
    }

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
            Models read = new Models(new HashMap<>(), new HashMap<>());
            Map<UUID, Fixtures.Fixture> events = new HashMap<>();
            List<Inputs> inputs = new ArrayList<>();
            Map<UUID, String> refused = new TreeMap<>();
            for (MarketRequest request : command.markets()) {
                current[0] = request.marketId();
                if (clock.instant().isAfter(deadline)) {
                    throw new Problem(ErrorKind.UNAVAILABLE, "OWNERS_TOO_SLOW", "The owners took too long", true);
                }

                if (request.strategy() != Strategy.DERIVED) {
                    inputs.add(read(scope, view, request, read, events));
                    continue;
                }
                try {
                    inputs.add(read(scope, view, sameAsMain(request, command), read, events));
                } catch (Problem unsupported) {
                    refused.put(request.marketId(), lineCode(unsupported));
                }
            }
            inputs = derive(scope, command, view, inputs, refused, current);
            List<Inputs> ready = inputs;
            return transaction.call(() -> write(caller, scope, command, hash, ready, refused, current));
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

    /** A line that cannot be supported is refused by itself; anything else concerns the whole calculation. */
    private static String lineCode(Problem problem) {
        if (problem.kind() == ErrorKind.UNAVAILABLE || "VERSION_CONFLICT".equals(problem.code())) {
            throw problem;
        }
        return problem.code();
    }

    /**
     * Calibrates once for each main line and prices its alternate lines. The price that the main line is about to get
     * is worked out here from the same inputs; the expected version keeps it the same until it is written.
     */
    private List<Inputs> derive(
            Scope scope,
            CalculatePrices command,
            PolicyView view,
            List<Inputs> inputs,
            Map<UUID, String> refused,
            UUID[] current) {
        Map<UUID, List<Inputs>> families = inputs.stream()
                .filter(input -> input.request().strategy() == Strategy.DERIVED)
                .collect(Collectors.groupingBy(
                        input -> input.request().mainMarketId(), TreeMap::new, Collectors.toList()));
        if (families.isEmpty()) {
            return inputs;
        }
        PricingPolicy policy = Policies.policy(view);
        Map<UUID, Inputs> ready = new LinkedHashMap<>();
        inputs.stream()
                .filter(input -> input.request().strategy() != Strategy.DERIVED)
                .forEach(input -> ready.put(input.request().marketId(), input));
        for (var family : families.entrySet()) {
            Inputs main = ready.get(family.getKey());
            current[0] = family.getKey();
            PriceVersion preview = transaction.readOnly(() -> next(
                    prices.current(scope, command.profileId(), family.getKey()).orElse(null),
                    main,
                    policy,
                    Policies.ladder(view),
                    now()));
            ModelSnapshot model = family.getValue().getFirst().model();
            // One calibration shapes the family, so one model version prices all of it.
            boolean mixed = family.getValue().stream()
                            .map(line -> line.request().modelId() + "/"
                                    + line.request().modelVersion())
                            .distinct()
                            .count()
                    > 1;
            String unfit = mixed ? "MIXED_MODELS" : unfit(scope, command.profileId(), main, family.getValue());
            if (unfit != null) {
                family.getValue().forEach(line -> refused.put(line.request().marketId(), unfit));
                continue;
            }
            Calibration calibration;
            try {
                calibration = FamilyLines.calibrate(main, preview, model, policy);
            } catch (Problem unsupported) {
                String code = lineCode(unsupported);
                family.getValue().forEach(line -> refused.put(line.request().marketId(), code));
                continue;
            }
            Rational mainLine = FamilyLines.homeLine(main.market(), main.rule(), model, main.side(), main.line());
            var from = new PriceBatch.Calibrated(
                    family.getKey(),
                    main.request().expectedVersion() + 1,
                    mainLine.toString(),
                    calibration.exponent(),
                    calibration.modelShare().toString(),
                    calibration.target().toString(),
                    FamilyLines.overround(main, preview, policy).toString());
            // Kept beside the main line so that the rounded family can be checked.
            ready.put(
                    family.getKey(), main.derived(main.proposal(), null, mainLine, FamilyLines.higherKey(main, model)));
            for (Inputs line : family.getValue()) {
                try {
                    ready.put(
                            line.request().marketId(),
                            line.derived(
                                    FamilyLines.proposal(main, line, calibration, preview, policy),
                                    from,
                                    FamilyLines.homeLine(
                                            line.market(), line.rule(), line.model(), line.side(), line.line()),
                                    FamilyLines.higherKey(line, line.model())));
                } catch (Problem unsupported) {
                    refused.put(line.request().marketId(), lineCode(unsupported));
                }
            }
        }
        return List.copyOf(ready.values());
    }

    /**
     * Why a carried price cannot shape these lines, or null. A derived price is no main line, and the model behind a
     * carried price is the one that its lines name, so that retiring it reaches them all.
     */
    private String unfit(Scope scope, UUID profileId, Inputs main, List<Inputs> lines) {
        if (main.request().strategy() != Strategy.CARRIED) {
            return null;
        }
        PriceBatch current = transaction.readOnly(() ->
                prices.current(scope, profileId, main.request().marketId()).orElseThrow(Problem::notFound));
        if (current.calibration() != null) {
            return "DERIVED_MAIN";
        }
        boolean otherModel = current.modelId() != null
                && lines.stream()
                        .anyMatch(line -> !current.modelId()
                                        .equals(line.request().modelId())
                                || !current.modelVersion().equals(line.request().modelVersion()));
        return otherModel ? "MIXED_MODELS" : null;
    }

    /**
     * A derived price is carried only with the main line that shaped it, at the version that did, and never beside
     * lines priced anew. Its values then stay in the order in which they were calculated together.
     *
     * @return what the carried batch was made from, naming the version that its main line is about to get
     */
    private PriceBatch.Calibrated carriedCalibration(
            Scope scope, UUID profileId, PriceBatch current, List<Inputs> all) {
        PriceBatch.Calibrated from = current.calibration();
        if (from == null) {
            return null;
        }
        Inputs main = all.stream()
                .filter(input -> input.request().marketId().equals(from.mainMarketId()))
                .findFirst()
                .orElse(null);
        boolean together = main != null
                && main.request().strategy() == Strategy.CARRIED
                && main.request().expectedVersion() == from.mainVersion()
                && all.stream()
                        .noneMatch(input -> input.request().strategy() == Strategy.DERIVED
                                && input.request().mainMarketId().equals(from.mainMarketId()));
        if (!together) {
            throw Problem.conflict("STALE_PRICE", "A derived price is carried only with its main line");
        }
        return new PriceBatch.Calibrated(
                from.mainMarketId(),
                from.mainVersion() + 1,
                from.mainLine(),
                from.exponent(),
                from.modelShare(),
                from.targetShare(),
                from.overround());
    }

    private Instant now() {
        // Microseconds, so that what is stored is what was answered.
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /** The same price, taken as expired, so that it holds no new one back. */
    private static PriceBatch lapsed(PriceBatch price, Instant at) {
        return new PriceBatch(
                price.marketId(),
                price.profileId(),
                price.version(),
                price.generationId(),
                price.rule(),
                price.strategy(),
                price.line(),
                price.selections(),
                price.overround(),
                price.policyVersion(),
                price.ladderVersion(),
                price.marketRevision(),
                price.eventId(),
                price.eventRevision(),
                price.modelId(),
                price.modelVersion(),
                price.artifactHash(),
                price.source(),
                price.quotedAt(),
                price.calculatedAt(),
                at,
                price.referencedAt(),
                price.calibration(),
                price.pricedEventRevision());
    }

    /** The next price of a market from what is current and what is proposed. */
    private static PriceVersion next(
            PriceBatch current, Inputs input, PricingPolicy policy, Ladder ladder, Instant now) {
        return PriceVersion.next(
                current == null ? null : version(current),
                input.request().expectedVersion(),
                input.rule(),
                input.line(),
                input.proposal(),
                policy,
                ladder,
                now);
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
        Map<UUID, Strategy> strategies =
                command.markets().stream().collect(Collectors.toMap(MarketRequest::marketId, MarketRequest::strategy));
        for (MarketRequest market : command.markets()) {
            boolean derived = market.strategy() == Strategy.DERIVED;
            Strategy main = market.mainMarketId() == null ? null : strategies.get(market.mainMarketId());
            if (derived) {
                requireNoOdds(market);
            }
            if (derived != (market.mainMarketId() != null)
                    || derived && (main == null || main == Strategy.DERIVED)
                    || derived && market.modelId() == null) {
                throw Problem.invalid(
                        "INVALID_REQUEST", "A derived market names a model and a main line of the same calculation");
            }
        }
        if (command.markets().stream()
                        .filter(market -> market.strategy() == Strategy.MODEL || market.strategy() == Strategy.DERIVED)
                        // A version that is left out is found from the fixture, or is that of the main line.
                        .filter(market -> market.modelId() == null || market.modelVersion() != null)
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
            // Only when there is one, so that commands recorded before keep their hash.
            if (market.mainMarketId() != null) {
                fields.add(market.mainMarketId());
            }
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

    /** A derived line that names no version takes that of its main line, when the main line names the same model. */
    private static MarketRequest sameAsMain(MarketRequest line, CalculatePrices command) {
        if (line.modelVersion() != null) {
            return line;
        }
        return command.markets().stream()
                .filter(main -> main.marketId().equals(line.mainMarketId()))
                .filter(main ->
                        main.strategy() == Strategy.MODEL && line.modelId().equals(main.modelId()))
                .findFirst()
                .map(main -> withVersion(line, main.modelVersion()))
                .orElse(line);
    }

    private static MarketRequest withVersion(MarketRequest request, Integer version) {
        return new MarketRequest(
                request.marketId(),
                request.marketRevision(),
                request.strategy(),
                request.selections(),
                request.expectedVersion(),
                request.modelId(),
                version,
                request.source(),
                request.quotedAt(),
                request.quotedLine(),
                request.redistribute(),
                request.mainMarketId());
    }

    private Inputs read(
            Scope scope, PolicyView view, MarketRequest asked, Models used, Map<UUID, Fixtures.Fixture> events) {
        MarketRequest request = asked;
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
        boolean quoted = request.strategy() == Strategy.REFERENCE
                || request.strategy() == Strategy.MANUAL
                || request.strategy() == Strategy.MANUAL_ONE_SIDE;
        if (quoted && request.source() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A stated price names its source");
        }
        // The revision that the fixture has now, not the one that the market was made at.
        Fixtures.Fixture fixture = events.computeIfAbsent(
                market.eventId(),
                event -> fixtures.current(scope.tenantId(), scope.bookId(), event)
                        .orElseThrow(() -> Problem.conflict("EVENT_UNKNOWN", "The event owner knows no such event")));
        if (fixture.revision() < market.eventRevision()) {
            throw Problem.conflict("EVENT_REVISION_CHANGED", "The event owner is behind the market");
        }
        // A fixture at its first revision has never changed, whatever the time of the quote.
        if (quoted
                && fixture.revision() > 1
                && request.quotedAt() != null
                && request.quotedAt().isBefore(fixture.statusChangedAt())) {
            throw Problem.conflict("REFERENCE_BEFORE_STATUS_CHANGE", "The price was stated before the status changed");
        }
        ModelSnapshot model = null;
        if (request.strategy() == Strategy.MODEL || request.strategy() == Strategy.DERIVED) {
            MarketCoverage.requireModelled(conditions, mapping.statisticCode());
            if (request.strategy() == Strategy.DERIVED && request.modelVersion() == null) {
                // Asked once, so that the lines of one model are priced with one version even if another is
                // approved in between.
                UUID modelId = request.modelId();
                int revision = fixture.revision();
                request = withVersion(
                        request,
                        used.versions()
                                .computeIfAbsent(
                                        modelId + "/" + revision,
                                        key -> models.covering(scope.tenantId(), scope.bookId(), modelId, revision)));
            }
            model = model(scope, request, market, fixture.revision(), mapping.statisticCode(), used);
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
                request,
                market,
                rule,
                terms.line(),
                unoriented,
                proposal(request, rule, terms, sides, roles, model),
                terms.side(),
                model,
                null,
                null,
                null,
                fixture.revision());
    }

    /** What one calculation has read of the model registry. */
    private record Models(Map<String, Integer> versions, Map<String, ModelSnapshot> snapshots) {}

    private ModelSnapshot model(
            Scope scope, MarketRequest request, PinnedMarket market, int eventRevision, String statistic, Models used) {
        if (request.modelId() == null || request.modelVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A model price names its model version");
        }
        // Families of one calculation may rest on different models, so the reads are told apart by all three.
        UUID modelId = request.modelId();
        int version = request.modelVersion();
        ModelSnapshot model = used.snapshots()
                .computeIfAbsent(
                        modelId + "/" + version + "/" + eventRevision,
                        key -> models.require(scope.tenantId(), scope.bookId(), modelId, version, eventRevision));
        if (!model.eventId().equals(market.eventId())
                || model.eventRevision() != eventRevision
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
            // Priced once its main line is known.
            case DERIVED -> {
                requireNoOdds(request);
                yield null;
            }
            case CARRIED -> {
                requireNoOdds(request);
                yield new PriceVersion.Proposal.Carried();
            }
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

    private static void requireNoOdds(MarketRequest request) {
        if (request.selections().stream().anyMatch(selection -> selection.american() != null)) {
            throw Problem.invalid("INVALID_REQUEST", "A calculated or carried price takes no stated odds");
        }
    }

    private static List<Pricer.Stated> stated(List<SelectionInput> selections, Map<String, Role> roles) {
        return selections.stream()
                .map(selection -> new Pricer.Stated(
                        selection.key(), roles.get(selection.key()), Odds.american(selection.american())))
                .toList();
    }

    private Generation write(
            Actor caller,
            Scope scope,
            CalculatePrices command,
            String hash,
            List<Inputs> inputs,
            Map<UUID, String> unsupported,
            UUID[] current) {
        // Until a market is written, a refusal concerns the whole command.
        current[0] = null;
        PolicyView view = requirePolicy(scope, command.policyVersion());
        PricingPolicy policy = Policies.policy(view);
        Ladder ladder = Policies.ladder(view);
        UUID generation = UUID.randomUUID();
        Instant now = now();
        if (!prices.record(scope, command.idempotencyKey(), hash, generation, caller.name(), command.reason())) {
            return repeat(scope, command.idempotencyKey(), hash).orElseThrow();
        }
        Map<UUID, String> refused = new TreeMap<>(unsupported);
        Map<UUID, PriceBatch> batches = new TreeMap<>();
        for (Inputs input : inputs) {
            UUID market = input.request().marketId();
            current[0] = market;
            try {
                policy.requireAllowed(input.request().strategy().name(), input.line());
                batches.put(
                        market,
                        price(scope, command.profileId(), generation, now, view, policy, ladder, input, inputs));
            } catch (Problem problem) {
                if (!isLine(scope, command.profileId(), input) || "STRATEGY_NOT_ALLOWED".equals(problem.code())) {
                    throw problem;
                }
                refused.put(market, lineCode(problem));
            }
        }
        refuseDisorderedFamilies(inputs, batches, refused);
        if (batches.isEmpty()) {
            // Only carried lines can all be refused: a derived line always comes with its main line.
            throw Problem.conflict(refused.values().iterator().next(), "No price of the calculation can be written");
        }
        List<UUID> members = List.copyOf(batches.keySet());
        // One lock order for every calculation, whatever order the caller listed the markets in.
        for (PriceBatch batch : batches.values()) {
            current[0] = batch.marketId();
            long expected = batch.version() - 1;
            if (!prices.append(scope, batch, expected)) {
                throw Problem.conflict("VERSION_CONFLICT", "The market has another price version");
            }
            facts.calculated(scope, batch, members);
        }
        current[0] = null;
        String key = command.idempotencyKey();
        refused.forEach((market, code) -> {
            UUID id = DerivedId.of("price-line", scope.tenantId(), scope.bookId(), key, hash, market, code);
            if (prices.refused(scope, id, key, market, caller.name(), code)) {
                facts.rejected(scope, id, command.profileId(), key, market, code);
            }
        });
        return new Generation(
                generation,
                List.copyOf(batches.values()),
                refused.entrySet().stream()
                        .map(entry -> new Generation.Refused(entry.getKey(), entry.getValue()))
                        .toList());
    }

    /** A line of a family, which can be refused by itself: derived now, or derived before and carried. */
    private boolean isLine(Scope scope, UUID profileId, Inputs input) {
        Strategy strategy = input.request().strategy();
        return strategy == Strategy.DERIVED
                || strategy == Strategy.CARRIED
                        && prices.current(scope, profileId, input.request().marketId())
                                .map(current -> current.calibration() != null)
                                .orElse(false);
    }

    private static void refuseDisorderedFamilies(
            List<Inputs> inputs, Map<UUID, PriceBatch> batches, Map<UUID, String> refused) {
        Map<UUID, List<Inputs>> families = inputs.stream()
                .filter(input -> input.calibrated() != null
                        && batches.containsKey(input.request().marketId()))
                .collect(Collectors.groupingBy(input -> input.calibrated().mainMarketId()));
        families.forEach((mainMarket, lines) -> {
            Inputs main = inputs.stream()
                    .filter(input -> input.request().marketId().equals(mainMarket))
                    .findFirst()
                    .orElseThrow();
            List<Inputs> family = new ArrayList<>(lines);
            family.add(main);
            Map<UUID, String> higher = family.stream()
                    .collect(Collectors.toMap(input -> input.request().marketId(), Inputs::higherKey));
            boolean ordered = FamilyLines.ordered(
                    main.rule(),
                    family.stream()
                            .map(input -> Map.entry(
                                    input.homeLine(),
                                    batches.get(input.request().marketId())))
                            .toList(),
                    higher);
            if (!ordered) {
                lines.forEach(line -> {
                    batches.remove(line.request().marketId());
                    refused.put(line.request().marketId(), "FAMILY_ORDER");
                });
            }
        });
    }

    private PriceBatch price(
            Scope scope,
            UUID profileId,
            UUID generation,
            Instant now,
            PolicyView view,
            PricingPolicy policy,
            Ladder ladder,
            Inputs input,
            List<Inputs> all) {
        MarketRequest request = input.request();
        PinnedMarket market = input.market();
        PriceBatch current =
                prices.current(scope, profileId, request.marketId()).orElse(null);
        boolean carried = request.strategy() == Strategy.CARRIED;
        // A price keeps the policy it was made under, so that a change of policy still reaches it.
        if (carried && current != null && current.policyVersion() != view.version()) {
            throw Problem.conflict("POLICY_CHANGED", "The price was made under an earlier policy");
        }
        boolean otherRevision =
                current != null && !Integer.valueOf(input.pricedEventRevision()).equals(current.pricedEventRevision());
        if (otherRevision && (carried || request.strategy() == Strategy.MANUAL_ONE_SIDE)) {
            throw Problem.conflict("EVENT_REVISION_CHANGED", "The price was made for another revision of the event");
        }
        // A line made for an earlier revision of the event has no live price to move from.
        PriceVersion next = next(
                otherRevision && request.strategy() == Strategy.DERIVED ? lapsed(current, now) : current,
                input,
                policy,
                ladder,
                now);
        PriceVersion.Basis basis = next.basis();
        Map<String, String> stated = new HashMap<>();
        request.selections().stream()
                .filter(selection -> selection.american() != null)
                .forEach(selection -> stated.put(selection.key(), selection.american()));
        if (carried) {
            current.selections().stream()
                    .filter(selection -> selection.stated() != null)
                    .forEach(selection -> stated.put(selection.key(), selection.stated()));
        }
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
                carried ? current.source() : request.source(),
                carried ? current.quotedAt() : request.quotedAt(),
                now,
                next.validUntil(),
                next.referencedAt(),
                carried ? carriedCalibration(scope, profileId, current, all) : input.calibrated(),
                input.pricedEventRevision());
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
                                selection.fairShare() == null ? null : Rational.parse(selection.fairShare())))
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
