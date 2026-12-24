package com.ebenyra.marketcatalog.domain.service.services;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.entities.Market;
import com.ebenyra.marketcatalog.domain.core.entities.MarketChange;
import com.ebenyra.marketcatalog.domain.core.policies.Selections;
import com.ebenyra.marketcatalog.domain.core.policies.Specifiers;
import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.FixtureFacts;
import com.ebenyra.marketcatalog.domain.core.valueobjects.MarketState;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.core.valueobjects.Specifier;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SportSchema;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.CreateMarket;
import com.ebenyra.marketcatalog.domain.service.dto.message.FixtureSnapshot;
import com.ebenyra.marketcatalog.domain.service.dto.message.MarketFact;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketHistory;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import com.ebenyra.marketcatalog.domain.service.mappers.Definitions;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.DefinitionRepository;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketReceipts;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketRepository;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.MarketService;
import com.ebenyra.marketcatalog.domain.service.ports.output.CatalogSports;
import com.ebenyra.marketcatalog.domain.service.ports.output.Fixtures;
import com.ebenyra.marketcatalog.domain.service.ports.output.message.MarketFacts;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

public final class MarketServiceImpl implements MarketService {

    private final MarketRepository markets;
    private final DefinitionRepository definitions;
    private final MarketReceipts receipts;
    private final MarketFacts facts;
    private final CatalogSports catalog;
    private final Fixtures fixtures;
    private final UnitOfWork transaction;
    private final Clock clock;

    public MarketServiceImpl(
            MarketRepository markets,
            DefinitionRepository definitions,
            MarketReceipts receipts,
            MarketFacts facts,
            CatalogSports catalog,
            Fixtures fixtures,
            UnitOfWork transaction,
            Clock clock) {
        this.markets = markets;
        this.definitions = definitions;
        this.receipts = receipts;
        this.facts = facts;
        this.catalog = catalog;
        this.fixtures = fixtures;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** The local definitions of a template revision that something new may be built on. */
    private record Usable(int templateRevision, TemplateBinding binding, TypeSchema type) {}

    @Override
    public MarketView create(CommandContext context, CreateMarket command) {
        if (command.eventId() == null || command.templateId() == null || command.periodCode() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A market names its event, its template and its period");
        }
        List<SelectionOption> options = options(command.selections());
        String hash = createHash(context, command, options);
        var earlier = transaction.snapshot(() -> receipts.find(context.tenantId(), context.idempotencyKey(), hash));
        if (earlier.isPresent()) {
            return Definitions.view(earlier.get().market());
        }
        // Local definitions first, then the owners, all before the write transaction.
        Usable seen = transaction.snapshot(() -> usable(context.tenantId(), command.templateId(), false));
        if (!seen.binding().periods().contains(command.periodCode())) {
            throw Problem.invalid("INVALID_PERIOD", "The template does not support the period");
        }
        FixtureFacts fixture = fixture(context, command.eventId());
        SportSchema sport = sport(context, seen.binding(), fixture);
        if (!sport.elapsedByPeriod().containsKey(command.periodCode())) {
            throw Problem.invalid("INVALID_PERIOD", "The sport does not have the period");
        }
        List<Specifier> specifiers = Specifiers.normalize(
                command.specifiers().stream()
                        .map(field -> new Specifiers.Stated(field.name(), field.value()))
                        .toList(),
                seen.type(),
                seen.binding(),
                fixture);
        Selections.requireValid(options, seen.type(), fixture);
        String specifierKey = Specifiers.encode(specifiers);

        Supplier<Market> creation = () -> {
            Usable current = usable(context.tenantId(), command.templateId(), true);
            if (current.templateRevision() != seen.templateRevision()) {
                throw Problem.conflict("STALE_REVISION", "The template changed while the market was checked");
            }
            TemplateBinding binding = current.binding();
            markets.findByKey(
                            context.tenantId(), command.eventId(), binding.typeId(), command.periodCode(), specifierKey)
                    .ifPresent(existing -> {
                        throw taken(existing, command.templateId(), current);
                    });
            Market market = new Market(
                    UUID.randomUUID(),
                    context.tenantId(),
                    command.eventId(),
                    fixture.revision(),
                    binding.typeId(),
                    binding.typeRevision(),
                    command.templateId(),
                    current.templateRevision(),
                    binding.sportId(),
                    binding.sportRevision(),
                    command.periodCode(),
                    specifiers,
                    specifierKey,
                    binding.ruleContractId(),
                    binding.ruleContractVersion(),
                    options,
                    MarketState.DRAFT,
                    1);
            if (command.define()) {
                Selections.requireComplete(options, current.type(), fixture);
                market = market.defined();
            }
            markets.create(market, context.actor(), context.reason());
            if (command.define()) {
                defined(context, market);
            }
            return market;
        };
        try {
            return apply(context, hash, creation);
        } catch (Problem refused) {
            if (!"MARKET_ALREADY_EXISTS".equals(refused.code())) {
                throw refused;
            }
            // The loser of a race learns only that the key is taken: it now reads by what.
            throw transaction.snapshot(() -> markets.findByKey(
                            context.tenantId(),
                            command.eventId(),
                            seen.binding().typeId(),
                            command.periodCode(),
                            specifierKey)
                    .map(existing -> taken(existing, command.templateId(), seen))
                    .orElse(refused));
        }
    }

    /** The same identity means the same only under the same template, rule, type and sport revisions. */
    private static Problem taken(Market existing, UUID templateId, Usable current) {
        boolean same = existing.templateId().equals(templateId)
                && existing.templateRevision() == current.templateRevision()
                && existing.sportRevision() == current.binding().sportRevision();
        return same
                ? Problem.conflict("MARKET_ALREADY_EXISTS", "The market already exists")
                : Problem.conflict(
                        "MARKET_KEY_CONFLICT", "A market with this identity has another meaning and keeps it");
    }

    @Override
    public MarketView select(
            CommandContext context, UUID marketId, Integer expectedRevision, List<CreateMarket.Selection> selections) {
        int expected = expected(expectedRevision);
        List<SelectionOption> added = options(selections == null ? List.of() : selections);
        List<Object> fields = new ArrayList<>(List.of("select", marketId, expected, context.reason()));
        added.forEach(option -> stated(fields, option));
        String hash = RequestHash.of(fields.toArray());
        return revalidated(context, marketId, hash, (market, usable, fixture) -> {
            requireRevision(market, expected);
            List<SelectionOption> all =
                    Stream.concat(market.selections().stream(), added.stream()).toList();
            Market changed = market.withSelections(all);
            Selections.requireValid(all, usable.type(), fixture);
            markets.save(changed, context.actor(), context.reason());
            return changed;
        });
    }

    @Override
    public MarketView define(CommandContext context, UUID marketId, Integer expectedRevision) {
        int expected = expected(expectedRevision);
        String hash = RequestHash.of("define", marketId, expected, context.reason());
        return revalidated(context, marketId, hash, (market, usable, fixture) -> {
            requireRevision(market, expected);
            Selections.requireComplete(market.selections(), usable.type(), fixture);
            Market changed = market.defined();
            markets.save(changed, context.actor(), context.reason());
            defined(context, changed);
            return changed;
        });
    }

    @Override
    public MarketView archive(CommandContext context, UUID marketId, Integer expectedRevision) {
        int expected = expected(expectedRevision);
        String hash = RequestHash.of("archive", marketId, expected, context.reason());
        return apply(context, hash, () -> {
            Market market = markets.lock(context.tenantId(), marketId).orElseThrow(Problem::notFound);
            requireRevision(market, expected);
            Market changed = market.archived();
            markets.save(changed, context.actor(), context.reason());
            // An offer of this market has to stop: a consumer can only learn that from a fact.
            fact(context, changed, "MarketArchived", "");
            return changed;
        });
    }

    @Override
    public MarketView get(UUID tenantId, UUID marketId) {
        return Definitions.view(
                transaction.snapshot(() -> markets.find(tenantId, marketId)).orElseThrow(Problem::notFound));
    }

    @Override
    public Page<MarketView> byEvent(UUID tenantId, UUID eventId, UUID after, int limit) {
        if (eventId == null || limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "An event and a limit between 1 and 100 are required");
        }
        List<Market> found = transaction.snapshot(() -> markets.byEvent(tenantId, eventId, after, limit + 1));
        boolean more = found.size() > limit;
        List<Market> page = more ? found.subList(0, limit) : found;
        return new Page<>(
                page.stream().map(Definitions::view).toList(),
                more ? page.getLast().id() : null);
    }

    @Override
    public MarketHistory history(UUID tenantId, UUID marketId, int after, int limit) {
        if (limit < 1 || limit > 100 || after < 0) {
            throw Problem.invalid("INVALID_REQUEST", "The limit is 1 to 100 and the revision not negative");
        }
        List<MarketChange> found = transaction.snapshot(() -> {
            markets.find(tenantId, marketId).orElseThrow(Problem::notFound);
            return markets.history(marketId, after, limit + 1);
        });
        boolean more = found.size() > limit;
        List<MarketChange> page = more ? found.subList(0, limit) : found;
        return new MarketHistory(
                marketId,
                page.stream()
                        .map(change -> new MarketHistory.Entry(
                                change.revision(),
                                change.state().name(),
                                change.actor(),
                                change.reason(),
                                change.recordedAt(),
                                change.selections()))
                        .toList(),
                more ? page.getLast().revision() : null);
    }

    private interface Change {
        Market apply(Market market, Usable usable, FixtureFacts fixture);
    }

    /** A change of a draft checks the references again: what was usable when it was made may no longer be. */
    private MarketView revalidated(CommandContext context, UUID marketId, String hash, Change change) {
        var earlier = transaction.snapshot(() -> receipts.find(context.tenantId(), context.idempotencyKey(), hash));
        if (earlier.isPresent()) {
            return Definitions.view(earlier.get().market());
        }
        Market seen = transaction
                .snapshot(() -> markets.find(context.tenantId(), marketId))
                .orElseThrow(Problem::notFound);
        Usable definition = transaction.snapshot(() -> usable(context.tenantId(), seen.templateId(), false));
        FixtureFacts fixture = fixture(context, seen.eventId());
        sport(context, definition.binding(), fixture);
        return apply(context, hash, () -> {
            Usable current = usable(context.tenantId(), seen.templateId(), true);
            Market market = markets.lock(context.tenantId(), marketId).orElseThrow(Problem::notFound);
            if (current.templateRevision() != market.templateRevision()) {
                throw Problem.conflict("UNUSABLE_REFERENCE", "The template revision of the market is superseded");
            }
            return change.apply(market, current, fixture);
        });
    }

    private Usable usable(UUID tenantId, UUID templateId, boolean lock) {
        Definition template = (lock
                        ? definitions.lockShared(tenantId, templateId)
                        : definitions.find(tenantId, templateId))
                .filter(found -> found.kind() == DefinitionKind.TEMPLATE)
                .orElseThrow(Problem::notFound);
        if (!template.usable(template.activeRevision()) || template.activeRevision() == 0) {
            throw Problem.conflict("UNUSABLE_REFERENCE", "The template has no usable revision");
        }
        TemplateBinding binding = definitions
                .revision(templateId, template.activeRevision())
                .orElseThrow(Problem::notFound)
                .template();
        Definition type = (lock
                        ? definitions.lockShared(tenantId, binding.typeId())
                        : definitions.find(tenantId, binding.typeId()))
                .orElseThrow(Problem::notFound);
        // A superseded type revision stays what the template pinned; an archived type takes nothing new.
        if (type.archived()) {
            throw Problem.conflict("UNUSABLE_REFERENCE", "The market type is archived");
        }
        DefinitionRevision schema =
                definitions.revision(binding.typeId(), binding.typeRevision()).orElseThrow(Problem::notFound);
        return new Usable(template.activeRevision(), binding, schema.type());
    }

    private FixtureFacts fixture(CommandContext context, UUID eventId) {
        FixtureSnapshot fixture = fixtures.current(context.tenantId(), context.bookId(), eventId)
                .orElseThrow(() -> Problem.conflict("UNUSABLE_REFERENCE", "The fixture does not exist in the scope"));
        FixtureFacts facts = new FixtureFacts(
                fixture.id(),
                fixture.revision(),
                fixture.status(),
                fixture.sportId(),
                fixture.sportRevision(),
                Set.copyOf(fixture.sides()),
                Set.copyOf(fixture.players()));
        if (!facts.definable()) {
            throw Problem.conflict("FIXTURE_NOT_DEFINABLE", "A " + facts.status() + " fixture takes no market");
        }
        return facts;
    }

    private SportSchema sport(CommandContext context, TemplateBinding binding, FixtureFacts fixture) {
        if (!binding.sportId().equals(fixture.sportId()) || binding.sportRevision() != fixture.sportRevision()) {
            throw Problem.conflict(
                    "INCOMPATIBLE_REFERENCE", "The template and the fixture are of another sport revision");
        }
        // Both owners already pinned this immutable schema; a newer sport revision is not a rewrite.
        return SportReader.pinned(catalog, context, binding.sportId(), binding.sportRevision());
    }

    private void defined(CommandContext context, Market market) {
        fact(context, market, "MarketDefined", "");
        market.selections().forEach(option -> fact(context, market, "SelectionDefined", option.key()));
    }

    private void fact(CommandContext context, Market market, String type, String subject) {
        facts.record(new MarketFact(
                type,
                market.tenantId(),
                "Market",
                market.id(),
                market.revision(),
                subject,
                market.eventId(),
                market.typeId(),
                market.periodCode(),
                market.specifierKey(),
                null,
                null,
                context.actor(),
                context.idempotencyKey(),
                clock.instant()));
    }

    private MarketView apply(CommandContext context, String hash, Supplier<Market> work) {
        return Definitions.view(transaction.call(() -> {
            var earlier = receipts.claim(context.tenantId(), context.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return earlier.get().market();
            }
            Market applied = work.get();
            receipts.complete(
                    context.tenantId(), context.idempotencyKey(), new MarketReceipts.Outcome(null, null, applied));
            return applied;
        }));
    }

    private static void requireRevision(Market market, int expected) {
        if (market.revision() != expected) {
            throw Problem.conflict("STALE_REVISION", "The market has another current revision");
        }
    }

    private static int expected(Integer revision) {
        if (revision == null) {
            throw Problem.invalid("INVALID_REQUEST", "The expected revision is required");
        }
        return revision;
    }

    private static List<SelectionOption> options(List<CreateMarket.Selection> selections) {
        if (selections.size() > Selections.MAX_SELECTIONS) {
            throw Problem.invalid("INVALID_SELECTION", "Too many selections");
        }
        return selections.stream()
                .map(selection -> new SelectionOption(selection.outcome(), selection.participantId()))
                .toList();
    }

    /** Both fields, so that a selection that states both never reads like one that states one. */
    private static void stated(List<Object> fields, SelectionOption option) {
        fields.add(option.outcome());
        fields.add(option.participantId());
    }

    private static String createHash(CommandContext context, CreateMarket command, List<SelectionOption> options) {
        List<Object> fields = new ArrayList<>(List.of(
                "create",
                command.eventId(),
                command.templateId(),
                command.periodCode(),
                command.define(),
                context.reason(),
                command.specifiers().size()));
        // The order in which conditions are stated means nothing.
        command.specifiers().stream()
                .sorted(Comparator.comparing(
                        CreateMarket.Specifier::name, Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(specifier -> {
                    fields.add(specifier.name());
                    fields.add(specifier.value());
                });
        options.forEach(option -> stated(fields, option));
        return RequestHash.of(fields.toArray());
    }
}
