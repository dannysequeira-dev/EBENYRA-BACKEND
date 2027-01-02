package com.ebenyra.tradingoperations.domain;

import java.util.UUID;

/** One version of a follow rule or of a family: the work that a person is responsible for. */
public record Work(Kind kind, UUID profileId, UUID eventId, String part, long version) {

    public enum Kind {
        RULE,
        FAMILY
    }

    public static Work rule(UUID profileId, UUID eventId, long version) {
        return new Work(Kind.RULE, profileId, eventId, "", version);
    }

    public static Work family(
            UUID profileId, UUID eventId, UUID templateId, String periodCode, String conditions, long version) {
        return new Work(Kind.FAMILY, profileId, eventId, templateId + "|" + periodCode + "|" + conditions, version);
    }

    public static Work family(FamilyConfig config) {
        return family(
                config.profileId(),
                config.eventId(),
                config.templateId(),
                config.periodCode(),
                config.conditions(),
                config.version());
    }
}
