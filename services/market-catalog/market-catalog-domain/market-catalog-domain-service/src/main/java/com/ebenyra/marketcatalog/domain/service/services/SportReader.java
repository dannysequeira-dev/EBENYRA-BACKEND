package com.ebenyra.marketcatalog.domain.service.services;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SportSchema;
import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.message.SportSnapshot;
import com.ebenyra.marketcatalog.domain.service.ports.output.CatalogSports;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** The sport revision that something new is built on: not archived, active, and the newest active one. */
final class SportReader {

    private SportReader() {}

    static SportSchema current(CatalogSports catalog, CommandContext context, UUID sportId, int revision) {
        SportSnapshot sport = catalog.sport(context.tenantId(), context.bookId(), sportId, revision)
                .orElseThrow(() -> unusable("The sport does not exist in the scope"));
        if (sport.archived()
                || sport.activeRevision() != revision
                || sport.revision() != revision
                || !"ACTIVE".equals(sport.state())) {
            throw unusable("The sport revision is archived, superseded or inactive");
        }
        List<String> roots = sport.periods().stream()
                .filter(period -> period.parent() == null)
                .map(SportSnapshot.Period::code)
                .toList();
        return new SportSchema(
                sport.periods().stream()
                        .collect(Collectors.toMap(
                                SportSnapshot.Period::code, period -> "ELAPSED".equals(period.clock()))),
                roots.size() == 1 ? roots.getFirst() : null,
                measures(sport.eventTypes()),
                measures(sport.statistics()));
    }

    private static Map<String, SportSchema.Measure> measures(List<SportSnapshot.Measure> list) {
        return list.stream()
                .collect(Collectors.toMap(
                        SportSnapshot.Measure::code,
                        measure -> new SportSchema.Measure(
                                Set.copyOf(measure.periods()), measure.subject(), measure.unit())));
    }

    private static Problem unusable(String message) {
        return Problem.conflict("UNUSABLE_REFERENCE", message);
    }
}
