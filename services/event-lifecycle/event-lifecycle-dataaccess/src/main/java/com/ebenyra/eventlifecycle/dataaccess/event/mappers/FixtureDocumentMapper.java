package com.ebenyra.eventlifecycle.dataaccess.event.mappers;

import com.ebenyra.eventlifecycle.dataaccess.event.entities.FixtureDocument;
import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.CatalogRef;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Participation;

public final class FixtureDocumentMapper {

    private FixtureDocumentMapper() {}

    public static FixtureDocument document(Fixture fixture) {
        return new FixtureDocument(
                1,
                fixture.id(),
                fixture.tenantId(),
                fixture.fixtureKey(),
                reference(fixture.sport()),
                reference(fixture.competition()),
                reference(fixture.season()),
                fixture.participants().stream()
                        .map(participation -> new FixtureDocument.Participant(
                                reference(participation.participant()),
                                participation.role(),
                                participation.roster().stream()
                                        .map(FixtureDocumentMapper::reference)
                                        .toList()))
                        .toList(),
                fixture.status().name(),
                fixture.scheduledStart(),
                fixture.revision(),
                fixture.statusChangedAt());
    }

    public static Fixture fixture(FixtureDocument document) {
        return new Fixture(
                document.id(),
                document.tenantId(),
                document.fixtureKey(),
                reference(document.sport()),
                reference(document.competition()),
                reference(document.season()),
                document.participants().stream()
                        .map(participant -> new Participation(
                                reference(participant.participant()),
                                participant.role(),
                                participant.roster().stream()
                                        .map(FixtureDocumentMapper::reference)
                                        .toList()))
                        .toList(),
                EventStatus.valueOf(document.status()),
                document.scheduledStart(),
                document.revision(),
                document.statusChangedAt());
    }

    private static FixtureDocument.Reference reference(CatalogRef reference) {
        return new FixtureDocument.Reference(reference.id(), reference.revision());
    }

    private static CatalogRef reference(FixtureDocument.Reference reference) {
        return new CatalogRef(reference.id(), reference.revision());
    }
}
