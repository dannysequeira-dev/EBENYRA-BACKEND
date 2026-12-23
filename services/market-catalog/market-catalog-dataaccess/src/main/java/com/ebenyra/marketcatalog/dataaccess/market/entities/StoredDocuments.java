package com.ebenyra.marketcatalog.dataaccess.market.entities;

import java.util.List;
import java.util.UUID;

/**
 * The stored answer of a command, a definition or a market, with the stored JSON forms of definition content and
 * specifiers that it is made of. Format 1.
 */
public record StoredDocuments(StoredDocuments.Definition definition, StoredDocuments.Market market) {

    public record Rule(String name, String kind, boolean required, Integer scale, String unit, List<String> options) {
        public Rule {
            options = List.copyOf(options);
        }
    }

    public record Type(List<Rule> specifiers, String participants, List<String> outcomes) {
        public Type {
            specifiers = List.copyOf(specifiers);
            outcomes = List.copyOf(outcomes);
        }
    }

    public record Template(
            UUID typeId,
            int typeRevision,
            UUID sportId,
            int sportRevision,
            List<String> periods,
            List<String> eventTypes,
            List<String> statistics,
            String ruleContractId,
            int ruleContractVersion) {
        public Template {
            periods = List.copyOf(periods);
            eventTypes = List.copyOf(eventTypes);
            statistics = List.copyOf(statistics);
        }
    }

    public record Content(Type type, Template template) {}

    public record Specifier(String name, String kind, String value) {}

    public record Selection(String outcome, UUID participantId) {}

    public record Market(MarketRow.Values values, List<Selection> selections) {
        public Market {
            selections = List.copyOf(selections);
        }
    }

    public record Definition(DefinitionRow.Values values, int revision, boolean active, String name, Content content) {}
}
