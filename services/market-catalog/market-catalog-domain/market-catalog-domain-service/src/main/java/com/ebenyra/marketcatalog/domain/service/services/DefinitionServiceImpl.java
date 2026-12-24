package com.ebenyra.marketcatalog.domain.service.services;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.policies.DefinitionRules;
import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SportSchema;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.DefinitionContent;
import com.ebenyra.marketcatalog.domain.service.dto.message.MarketFact;
import com.ebenyra.marketcatalog.domain.service.dto.response.DefinitionView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import com.ebenyra.marketcatalog.domain.service.mappers.Definitions;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.DefinitionRepository;
import com.ebenyra.marketcatalog.domain.service.ports.dataaccess.MarketReceipts;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.DefinitionService;
import com.ebenyra.marketcatalog.domain.service.ports.output.CatalogSports;
import com.ebenyra.marketcatalog.domain.service.ports.output.message.MarketFacts;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

public final class DefinitionServiceImpl implements DefinitionService {

    private final DefinitionRepository definitions;
    private final MarketReceipts receipts;
    private final MarketFacts facts;
    private final CatalogSports catalog;
    private final UnitOfWork transaction;
    private final Clock clock;

    public DefinitionServiceImpl(
            DefinitionRepository definitions,
            MarketReceipts receipts,
            MarketFacts facts,
            CatalogSports catalog,
            UnitOfWork transaction,
            Clock clock) {
        this.definitions = definitions;
        this.receipts = receipts;
        this.facts = facts;
        this.catalog = catalog;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Override
    public DefinitionView create(
            CommandContext context, String kind, String code, String name, DefinitionContent content) {
        DefinitionKind definitionKind = kind(kind);
        DefinitionRules.requireCode(code);
        DefinitionRevision first = revision(definitionKind, 1, name, content);
        String hash = hash(context, first, "create", definitionKind, code);
        return apply(context, hash, () -> {
            Definition definition =
                    new Definition(UUID.randomUUID(), context.tenantId(), definitionKind, code, 1, 0, 1, false);
            definitions.create(definition, first, context.actor(), context.reason());
            return new MarketReceipts.Outcome(definition, first, null);
        });
    }

    @Override
    public DefinitionView revise(
            CommandContext context,
            String kind,
            UUID id,
            Integer expectedRevision,
            String name,
            DefinitionContent content) {
        DefinitionKind definitionKind = kind(kind);
        int expected = expected(expectedRevision);
        DefinitionRevision draft = revision(definitionKind, expected + 1, name, content);
        String hash = hash(context, draft, "revise", definitionKind, id);
        return apply(context, hash, () -> {
            Definition changed = lockCurrent(context.tenantId(), definitionKind, id, expected)
                    .drafted();
            definitions.saveRevision(changed, draft, context.actor(), context.reason());
            return new MarketReceipts.Outcome(changed, draft, null);
        });
    }

    /**
     * A type is checked for coherence. A template is also checked against its usable type revision and the current
     * sport revision, which is read before the transaction.
     */
    @Override
    public DefinitionView activate(CommandContext context, String kind, UUID id, int revision) {
        DefinitionKind definitionKind = kind(kind);
        String hash = RequestHash.of("activate", definitionKind, id, revision, context.reason());
        var earlier = transaction.snapshot(() -> receipts.find(context.tenantId(), context.idempotencyKey(), hash));
        if (earlier.isPresent()) {
            return view(earlier.get());
        }
        DefinitionRevision draft = transaction.snapshot(() -> {
            require(context.tenantId(), definitionKind, id);
            return definitions.revision(id, revision).orElseThrow(Problem::notFound);
        });
        SportSchema sport = draft.template() == null
                ? null
                : SportReader.current(
                        catalog,
                        context,
                        draft.template().sportId(),
                        draft.template().sportRevision());
        return apply(context, hash, () -> {
            Definition current = lockCurrent(context.tenantId(), definitionKind, id, revision);
            if (current.activeRevision() == revision) {
                throw Problem.conflict("ALREADY_ACTIVE", "The revision is already active");
            }
            if (definitionKind == DefinitionKind.MARKET_TYPE) {
                DefinitionRules.requireType(draft.type());
            } else {
                TemplateBinding binding = draft.template();
                DefinitionRules.requireTemplate(binding, usableType(context.tenantId(), binding), sport);
            }
            Definition changed = current.activated(revision);
            definitions.activate(changed, revision, context.actor(), context.reason());
            templateChanged(context, changed);
            return new MarketReceipts.Outcome(
                    changed,
                    new DefinitionRevision(revision, true, draft.name(), draft.type(), draft.template()),
                    null);
        });
    }

    @Override
    public DefinitionView archive(CommandContext context, String kind, UUID id, Integer expectedRevision) {
        DefinitionKind definitionKind = kind(kind);
        int expected = expected(expectedRevision);
        String hash = RequestHash.of("archive", definitionKind, id, expected, context.reason());
        return apply(context, hash, () -> {
            Definition changed = lockCurrent(context.tenantId(), definitionKind, id, expected)
                    .retired();
            definitions.archive(changed, context.actor(), context.reason());
            templateChanged(context, changed);
            return new MarketReceipts.Outcome(
                    changed, definitions.revision(id, expected).orElseThrow(Problem::notFound), null);
        });
    }

    @Override
    public DefinitionView get(UUID tenantId, String kind, UUID id, Integer revision) {
        DefinitionKind definitionKind = kind(kind);
        return transaction.snapshot(() -> {
            Definition definition = require(tenantId, definitionKind, id);
            int wanted = revision != null
                    ? revision
                    : definition.activeRevision() > 0 ? definition.activeRevision() : definition.latestRevision();
            return Definitions.view(definition, definitions.revision(id, wanted).orElseThrow(Problem::notFound));
        });
    }

    @Override
    public Page<DefinitionView> templates(UUID tenantId, UUID sportId, String periodCode, UUID after, int limit) {
        if (sportId == null || limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "A sport and a limit between 1 and 100 are required");
        }
        if (periodCode != null) {
            DefinitionRules.requireCode(periodCode);
        }
        return transaction.snapshot(() -> {
            List<Definition> found = definitions.templates(tenantId, sportId, periodCode, after, limit + 1);
            boolean more = found.size() > limit;
            List<Definition> page = more ? found.subList(0, limit) : found;
            return new Page<>(
                    page.stream()
                            .map(definition -> Definitions.view(
                                    definition,
                                    definitions
                                            .revision(definition.id(), definition.activeRevision())
                                            .orElseThrow(Problem::notFound)))
                            .toList(),
                    more ? page.getLast().id() : null);
        });
    }

    @Override
    public Page<DefinitionView> list(UUID tenantId, String kind, UUID after, int limit) {
        DefinitionKind definitionKind = kind(kind);
        if (limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "A limit between 1 and 100 is required");
        }
        return transaction.snapshot(() -> {
            List<Definition> found = definitions.list(tenantId, definitionKind, after, limit + 1);
            boolean more = found.size() > limit;
            List<Definition> page = more ? found.subList(0, limit) : found;
            return new Page<>(
                    page.stream()
                            .map(definition -> Definitions.view(
                                    definition,
                                    definitions
                                            .revision(definition.id(), definition.latestRevision())
                                            .orElseThrow(Problem::notFound)))
                            .toList(),
                    more ? page.getLast().id() : null);
        });
    }

    private TypeSchema usableType(UUID tenantId, TemplateBinding binding) {
        Definition type = definitions
                .lockShared(tenantId, binding.typeId())
                .filter(found -> found.kind() == DefinitionKind.MARKET_TYPE && found.usable(binding.typeRevision()))
                .orElseThrow(() -> Problem.conflict("UNUSABLE_REFERENCE", "The market type revision is not usable"));
        return definitions
                .revision(type.id(), binding.typeRevision())
                .orElseThrow(Problem::notFound)
                .type();
    }

    private void templateChanged(CommandContext context, Definition definition) {
        if (definition.kind() == DefinitionKind.TEMPLATE) {
            facts.record(new MarketFact(
                    "MarketTemplateChanged",
                    definition.tenantId(),
                    "MarketTemplate",
                    definition.id(),
                    definition.version(),
                    "",
                    null,
                    null,
                    null,
                    null,
                    definition.activeRevision(),
                    definition.archived(),
                    context.actor(),
                    context.idempotencyKey(),
                    clock.instant()));
        }
    }

    private DefinitionView apply(CommandContext context, String hash, Supplier<MarketReceipts.Outcome> work) {
        return view(transaction.call(() -> {
            var earlier = receipts.claim(context.tenantId(), context.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return earlier.get();
            }
            MarketReceipts.Outcome applied = work.get();
            receipts.complete(context.tenantId(), context.idempotencyKey(), applied);
            return applied;
        }));
    }

    private static DefinitionView view(MarketReceipts.Outcome outcome) {
        return Definitions.view(outcome.definition(), outcome.revision());
    }

    private Definition require(UUID tenantId, DefinitionKind kind, UUID id) {
        return definitions
                .find(tenantId, id)
                .filter(found -> found.kind() == kind)
                .orElseThrow(Problem::notFound);
    }

    private Definition lockCurrent(UUID tenantId, DefinitionKind kind, UUID id, int expectedRevision) {
        Definition current = definitions
                .lock(tenantId, id)
                .filter(found -> found.kind() == kind)
                .orElseThrow(Problem::notFound);
        if (current.archived()) {
            throw Problem.conflict("ARCHIVED", "The definition is archived");
        }
        if (current.latestRevision() != expectedRevision) {
            throw Problem.conflict("STALE_REVISION", "The definition has another newest revision");
        }
        return current;
    }

    private static DefinitionKind kind(String kind) {
        return "MARKET_TYPE".equals(kind) ? DefinitionKind.MARKET_TYPE : DefinitionKind.TEMPLATE;
    }

    private static int expected(Integer revision) {
        if (revision == null) {
            throw Problem.invalid("INVALID_REQUEST", "The expected revision is required");
        }
        return revision;
    }

    private static DefinitionRevision revision(
            DefinitionKind kind, int number, String name, DefinitionContent content) {
        if (name == null || name.isBlank() || name.length() > 200 || name.indexOf(0) >= 0) {
            throw Problem.invalid("INVALID_DEFINITION", "A name of at most 200 characters is required");
        }
        boolean isType = kind == DefinitionKind.MARKET_TYPE;
        if (content == null || (content.type() != null) != isType || (content.template() != null) == isType) {
            throw Problem.invalid("INVALID_DEFINITION", "The content does not fit the kind of the definition");
        }
        DefinitionRevision revision = new DefinitionRevision(
                number,
                false,
                name,
                isType ? Definitions.type(content.type()) : null,
                isType ? null : Definitions.template(content.template()));
        // A draft is kept for ever: it is bounded from the start.
        if (content.toString().length() > 16_000 || content.toString().indexOf(0) >= 0) {
            throw Problem.invalid("INVALID_DEFINITION", "The definition is too large or holds a NUL character");
        }
        return revision;
    }

    /** Every value is a field of its own, with the length of each list before it. */
    private static String hash(CommandContext context, DefinitionRevision revision, Object... command) {
        List<Object> fields = new ArrayList<>(List.of(command));
        fields.add(revision.revision());
        fields.add(revision.name());
        fields.add(context.reason());
        TypeSchema type = revision.type();
        if (type != null) {
            fields.add(type.participants());
            fields.add(type.outcomes().size());
            fields.addAll(type.outcomes());
            fields.add(type.specifiers().size());
            type.specifiers().forEach(rule -> {
                fields.add(rule.name());
                fields.add(rule.kind());
                fields.add(rule.required());
                fields.add(rule.scale());
                fields.add(rule.unit());
                fields.add(rule.options().size());
                fields.addAll(rule.options());
            });
        }
        TemplateBinding template = revision.template();
        if (template != null) {
            fields.add(template.typeId());
            fields.add(template.typeRevision());
            fields.add(template.sportId());
            fields.add(template.sportRevision());
            for (List<String> list : List.of(template.periods(), template.eventTypes(), template.statistics())) {
                fields.add(list.size());
                fields.addAll(list);
            }
            fields.add(template.ruleContractId());
            fields.add(template.ruleContractVersion());
        }
        return RequestHash.of(fields.toArray());
    }
}
