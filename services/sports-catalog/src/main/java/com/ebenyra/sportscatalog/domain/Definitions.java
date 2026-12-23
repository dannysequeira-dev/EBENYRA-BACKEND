package com.ebenyra.sportscatalog.domain;

import java.util.ArrayList;
import java.util.List;

/** The content of a definition as a flat, unambiguous sequence of values. */
public final class Definitions {

    private Definitions() {}

    public static List<Object> fields(Definition definition) {
        List<Object> fields = new ArrayList<>();
        switch (definition) {
            case Definition.Sport sport -> {
                fields.add(sport.scoring() == null ? null : sport.scoring().unit());
                fields.add(sport.scoring() == null ? null : sport.scoring().value());
                fields.add(sport.periods().size());
                sport.periods().forEach(period -> {
                    fields.add(period.code());
                    fields.add(period.parent());
                    fields.add(period.ordinal());
                    fields.add(period.clock());
                });
                add(fields, sport.eventTypes());
                add(fields, sport.statistics());
            }
            case Definition.Competition competition -> {}
            case Definition.Season season -> {
                fields.add(season.participantIds().size());
                fields.addAll(season.participantIds());
            }
            case Definition.Participant participant -> {
                fields.add(participant.type());
                fields.add(participant.rosterIds().size());
                fields.addAll(participant.rosterIds());
            }
        }
        return fields;
    }

    private static void add(List<Object> fields, List<Definition.Measure> measures) {
        fields.add(measures.size());
        measures.forEach(measure -> {
            fields.add(measure.code());
            fields.add(measure.subject());
            fields.add(measure.value());
            fields.add(measure.unit());
            fields.add(measure.periods().size());
            fields.addAll(measure.periods());
        });
    }
}
