package com.ebenyra.marketcatalog.dataaccess.market.mappers;

import com.ebenyra.marketcatalog.dataaccess.market.entities.DefinitionRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.MarketRow;
import com.ebenyra.marketcatalog.dataaccess.market.entities.StoredDocuments;
import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.entities.Market;
import com.ebenyra.marketcatalog.domain.core.valueobjects.DefinitionKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.MarketState;
import com.ebenyra.marketcatalog.domain.core.valueobjects.ParticipantOptions;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.core.valueobjects.Specifier;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierRule;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Between stored rows and documents and the domain. Stored forms never leave data access. */
public final class StoredMapper {

    private final JsonMapper json;

    public StoredMapper(JsonMapper json) {
        this.json = json;
    }

    public String encode(Object document) {
        return json.writeValueAsString(document);
    }

    public <T> T decode(String text, Class<T> shape) {
        return json.readValue(text, shape);
    }

    public static DefinitionRow.Values values(Definition definition) {
        return new DefinitionRow.Values(
                definition.id(),
                definition.tenantId(),
                definition.kind().name(),
                definition.code(),
                definition.latestRevision(),
                definition.activeRevision(),
                definition.version(),
                definition.archived());
    }

    public static Definition definition(DefinitionRow.Values values) {
        return new Definition(
                values.id(),
                values.tenantId(),
                DefinitionKind.valueOf(values.kind()),
                values.code(),
                values.latestRevision(),
                values.activeRevision(),
                values.version(),
                values.archived());
    }

    public static StoredDocuments.Content content(DefinitionRevision revision) {
        TypeSchema type = revision.type();
        TemplateBinding template = revision.template();
        return new StoredDocuments.Content(
                type == null
                        ? null
                        : new StoredDocuments.Type(
                                type.specifiers().stream()
                                        .map(rule -> new StoredDocuments.Rule(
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
                        : new StoredDocuments.Template(
                                template.typeId(),
                                template.typeRevision(),
                                template.sportId(),
                                template.sportRevision(),
                                template.periods(),
                                template.eventTypes(),
                                template.statistics(),
                                template.ruleContractId(),
                                template.ruleContractVersion()));
    }

    public static DefinitionRevision revision(
            int revision, boolean active, String name, StoredDocuments.Content content) {
        StoredDocuments.Type type = content.type();
        StoredDocuments.Template template = content.template();
        return new DefinitionRevision(
                revision,
                active,
                name,
                type == null
                        ? null
                        : new TypeSchema(
                                type.specifiers().stream()
                                        .map(rule -> new SpecifierRule(
                                                rule.name(),
                                                SpecifierKind.valueOf(rule.kind()),
                                                rule.required(),
                                                rule.scale(),
                                                rule.unit(),
                                                rule.options()))
                                        .toList(),
                                ParticipantOptions.valueOf(type.participants()),
                                type.outcomes()),
                template == null
                        ? null
                        : new TemplateBinding(
                                template.typeId(),
                                template.typeRevision(),
                                template.sportId(),
                                template.sportRevision(),
                                template.periods(),
                                template.eventTypes(),
                                template.statistics(),
                                template.ruleContractId(),
                                template.ruleContractVersion()));
    }

    public MarketRow.Values values(Market market) {
        return new MarketRow.Values(
                market.id(),
                market.tenantId(),
                market.eventId(),
                market.eventRevision(),
                market.typeId(),
                market.typeRevision(),
                market.templateId(),
                market.templateRevision(),
                market.sportId(),
                market.sportRevision(),
                market.periodCode(),
                encode(market.specifiers().stream()
                        .map(specifier -> new StoredDocuments.Specifier(
                                specifier.name(), specifier.kind().name(), specifier.value()))
                        .toList()),
                market.specifierKey(),
                market.ruleContractId(),
                market.ruleContractVersion(),
                market.state().name(),
                market.revision());
    }

    public Market market(MarketRow.Values values, List<SelectionOption> selections) {
        List<Specifier> specifiers = List.of(decode(values.specifiers(), StoredDocuments.Specifier[].class)).stream()
                .map(stored -> new Specifier(stored.name(), SpecifierKind.valueOf(stored.kind()), stored.value()))
                .toList();
        return new Market(
                values.id(),
                values.tenantId(),
                values.eventId(),
                values.eventRevision(),
                values.typeId(),
                values.typeRevision(),
                values.templateId(),
                values.templateRevision(),
                values.sportId(),
                values.sportRevision(),
                values.periodCode(),
                specifiers,
                values.specifierKey(),
                values.ruleContractId(),
                values.ruleContractVersion(),
                selections,
                MarketState.valueOf(values.state()),
                values.revision());
    }
}
