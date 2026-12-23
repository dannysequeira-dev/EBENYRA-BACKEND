package com.ebenyra.marketcatalog.domain.service.mappers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.entities.Market;
import com.ebenyra.marketcatalog.domain.core.valueobjects.ParticipantOptions;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierRule;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import com.ebenyra.marketcatalog.domain.service.dto.command.DefinitionContent;
import com.ebenyra.marketcatalog.domain.service.dto.response.DefinitionView;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketView;
import java.util.Arrays;

public final class Definitions {

    private Definitions() {}

    public static TypeSchema type(DefinitionContent.Type type) {
        return new TypeSchema(
                type.specifiers().stream()
                        .map(rule -> new SpecifierRule(
                                rule.name(),
                                named(SpecifierKind.values(), rule.kind()),
                                rule.required(),
                                rule.scale(),
                                rule.unit(),
                                rule.options()))
                        .toList(),
                named(ParticipantOptions.values(), type.participants()),
                type.outcomes());
    }

    public static TemplateBinding template(DefinitionContent.Template template) {
        if (template.typeId() == null
                || template.typeRevision() == null
                || template.sportId() == null
                || template.sportRevision() == null
                || template.ruleContractVersion() == null) {
            throw Problem.invalid("INVALID_DEFINITION", "A template names its type, its sport and its settlement rule");
        }
        return new TemplateBinding(
                template.typeId(),
                template.typeRevision(),
                template.sportId(),
                template.sportRevision(),
                template.periods(),
                template.eventTypes(),
                template.statistics(),
                template.ruleContractId(),
                template.ruleContractVersion());
    }

    private static <E extends Enum<E>> E named(E[] values, String name) {
        return Arrays.stream(values)
                .filter(value -> value.name().equals(name))
                .findFirst()
                .orElseThrow(() -> Problem.invalid("INVALID_DEFINITION", "An unknown value is stated"));
    }

    public static DefinitionView view(Definition definition, DefinitionRevision revision) {
        TypeSchema type = revision.type();
        TemplateBinding template = revision.template();
        DefinitionContent content = new DefinitionContent(
                type == null
                        ? null
                        : new DefinitionContent.Type(
                                type.specifiers().stream()
                                        .map(rule -> new DefinitionContent.Rule(
                                                rule.name(),
                                                rule.kind().name(),
                                                rule.required(),
                                                rule.scale(),
                                                rule.unit(),
                                                rule.options()))
                                        .toList(),
                                type.participants().name(),
                                type.outcomes()),
                template == null
                        ? null
                        : new DefinitionContent.Template(
                                template.typeId(),
                                template.typeRevision(),
                                template.sportId(),
                                template.sportRevision(),
                                template.periods(),
                                template.eventTypes(),
                                template.statistics(),
                                template.ruleContractId(),
                                template.ruleContractVersion()));
        return new DefinitionView(
                definition.id(),
                definition.tenantId(),
                definition.kind().name(),
                definition.code(),
                definition.latestRevision(),
                definition.activeRevision(),
                definition.archived(),
                revision.revision(),
                revision.active() ? "ACTIVE" : "DRAFT",
                revision.name(),
                content);
    }

    public static MarketView view(Market market) {
        return new MarketView(
                market.id(),
                market.tenantId(),
                market.state().name(),
                market.revision(),
                new MarketView.Reference(market.eventId(), market.eventRevision()),
                new MarketView.Reference(market.typeId(), market.typeRevision()),
                new MarketView.Reference(market.templateId(), market.templateRevision()),
                new MarketView.Reference(market.sportId(), market.sportRevision()),
                market.periodCode(),
                market.specifiers().stream()
                        .map(specifier -> new MarketView.Specifier(
                                specifier.name(), specifier.kind().name(), specifier.value()))
                        .toList(),
                market.ruleContractId(),
                market.ruleContractVersion(),
                // The rule is a symbolic reference: nothing can settle on it yet.
                false,
                market.selections().stream().map(Definitions::selection).toList());
    }

    private static MarketView.Selection selection(SelectionOption option) {
        return new MarketView.Selection(option.key(), option.outcome(), option.participantId());
    }
}
