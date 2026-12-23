package com.ebenyra.eventlifecycle.domain.service.services;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.CatalogRef;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Participation;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CommandContext;
import com.ebenyra.eventlifecycle.domain.service.dto.message.CatalogEntry;
import com.ebenyra.eventlifecycle.domain.service.ports.output.CatalogReferences;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Whether the references of a new fixture are usable for something new: each entry not archived, the named revision
 * the active one, the hierarchy and the memberships as stated. An archive does not cascade, so every level is read.
 */
final class CatalogCheck {

    /** All the reads of one command together. */
    private static final Duration DEADLINE = Duration.ofSeconds(15);

    private final CatalogReferences catalog;
    private final CommandContext context;
    private final Clock clock;
    private final Instant deadline;

    CatalogCheck(CatalogReferences catalog, CommandContext context, Clock clock) {
        this.catalog = catalog;
        this.context = context;
        this.clock = clock;
        this.deadline = clock.instant().plus(DEADLINE);
    }

    void require(CatalogRef sport, CatalogRef competition, CatalogRef season, List<Participation> participants) {
        usable("sports", sport, null);
        usable("competitions", competition, sport.id());
        CatalogEntry listed = usable("seasons", season, competition.id());
        for (Participation participation : participants) {
            UUID id = participation.participant().id();
            if (!listed.members().contains(id)) {
                throw unusable("A participant is not of the season");
            }
            CatalogEntry side = usable("participants", participation.participant(), sport.id());
            for (CatalogRef member : participation.roster()) {
                if (!side.members().contains(member.id())) {
                    throw unusable("A named player is not of the roster of the participant");
                }
                usable("participants", member, sport.id());
            }
        }
    }

    private CatalogEntry usable(String collection, CatalogRef reference, UUID parentId) {
        if (clock.instant().isAfter(deadline)) {
            throw new Problem(ErrorKind.UNAVAILABLE, "CATALOG_UNAVAILABLE", "The catalog did not answer in time", true);
        }
        CatalogEntry entry = catalog.read(
                        context.tenantId(), context.bookId(), collection, reference.id(), reference.revision())
                .orElseThrow(() -> unusable("A referenced entry does not exist in the scope"));
        boolean current = !entry.archived()
                && entry.activeRevision() == reference.revision()
                && entry.revision() == reference.revision()
                && "ACTIVE".equals(entry.state());
        if (!current || (parentId != null && !parentId.equals(entry.parentId()))) {
            throw unusable("A referenced entry is archived, superseded, inactive or of another parent");
        }
        return entry;
    }

    private static Problem unusable(String message) {
        return Problem.conflict("UNUSABLE_REFERENCE", message);
    }
}
