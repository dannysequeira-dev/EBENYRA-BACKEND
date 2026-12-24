package com.ebenyra.eventlifecycle.domain.service.mappers;

import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.CatalogRef;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import com.ebenyra.eventlifecycle.domain.service.dto.response.CommandReply;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventView;
import com.ebenyra.eventlifecycle.domain.service.dto.response.RelationshipView;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.EventReceipts;

public final class EventViews {

    private EventViews() {}

    public static EventView view(Fixture fixture) {
        return new EventView(
                fixture.id(),
                fixture.tenantId(),
                fixture.fixtureKey(),
                reference(fixture.sport()),
                reference(fixture.competition()),
                reference(fixture.season()),
                fixture.participants().stream()
                        .map(participation -> new EventView.Participant(
                                reference(participation.participant()),
                                participation.role(),
                                participation.roster().stream()
                                        .map(EventViews::reference)
                                        .toList()))
                        .toList(),
                fixture.status().name(),
                fixture.scheduledStart(),
                fixture.revision(),
                fixture.statusChangedAt());
    }

    public static CommandReply reply(EventReceipts.Outcome outcome) {
        Relationship link = outcome.relationship();
        return new CommandReply(
                outcome.fixtures().stream().map(EventViews::view).toList(),
                link == null
                        ? null
                        : new RelationshipView(link.id(), link.type().name(), link.sourceId(), link.targetId()));
    }

    private static EventView.Reference reference(CatalogRef reference) {
        return new EventView.Reference(reference.id(), reference.revision());
    }
}
