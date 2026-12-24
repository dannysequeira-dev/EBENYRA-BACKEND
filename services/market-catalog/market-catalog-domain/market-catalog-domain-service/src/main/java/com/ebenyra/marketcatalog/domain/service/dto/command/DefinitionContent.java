package com.ebenyra.marketcatalog.domain.service.dto.command;

import java.util.List;
import java.util.UUID;

/** The stated content of a definition revision: exactly one of the two is present. */
public record DefinitionContent(Type type, Template template) {

    public record Rule(String name, String kind, boolean required, Integer scale, String unit, List<String> options) {
        public Rule {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    public record Type(List<Rule> specifiers, String participants, List<String> outcomes) {
        public Type {
            specifiers = specifiers == null ? List.of() : List.copyOf(specifiers);
            outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        }
    }

    public record Template(
            UUID typeId,
            Integer typeRevision,
            UUID sportId,
            Integer sportRevision,
            List<String> periods,
            List<String> eventTypes,
            List<String> statistics,
            String ruleContractId,
            Integer ruleContractVersion) {
        public Template {
            periods = periods == null ? List.of() : List.copyOf(periods);
            eventTypes = eventTypes == null ? List.of() : List.copyOf(eventTypes);
            statistics = statistics == null ? List.of() : List.copyOf(statistics);
        }
    }
}
