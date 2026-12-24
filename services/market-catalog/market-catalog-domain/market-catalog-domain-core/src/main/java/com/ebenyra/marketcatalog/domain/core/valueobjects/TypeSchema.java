package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.List;

/** What a market type states: its conditions and the shape of its selections. */
public record TypeSchema(List<SpecifierRule> specifiers, ParticipantOptions participants, List<String> outcomes) {
    public TypeSchema {
        specifiers = specifiers == null ? List.of() : List.copyOf(specifiers);
        outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
    }
}
