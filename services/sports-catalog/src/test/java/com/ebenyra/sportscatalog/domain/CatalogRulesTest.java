package com.ebenyra.sportscatalog.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CatalogRulesTest {

    private static final Definition.Scoring SCORE = new Definition.Scoring("GOALS", Definition.ValueKind.COUNT);
    private static final Definition.Period FULL = new Definition.Period("FULL", null, 1, Definition.ClockBasis.ELAPSED);

    private static Definition.Sport sport(List<Definition.Period> periods, Definition.Measure... events) {
        return new Definition.Sport(SCORE, periods, List.of(events), List.of());
    }

    private static Definition.Measure measure(Definition.ValueKind value, String unit, String... periods) {
        return new Definition.Measure("GOAL", Definition.Subject.SIDE, value, unit, List.of(periods));
    }

    private static void refused(Definition definition) {
        assertThatThrownBy(() -> CatalogRules.requireComplete(definition))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_DEFINITION"));
    }

    @Test
    void aCompleteSchemaIsAccepted() {
        assertThatCode(() -> CatalogRules.requireComplete(
                        sport(List.of(FULL), measure(Definition.ValueKind.OCCURRENCE, null, "FULL"))))
                .doesNotThrowAnyException();
    }

    @Test
    void anIncoherentSchemaIsRefused() {
        refused(new Definition.Sport(null, List.of(FULL), List.of(), List.of()));
        refused(sport(List.of()));
        refused(sport(List.of(FULL, FULL)));
        refused(sport(List.of(new Definition.Period("H1", "NONE_SUCH", 1, Definition.ClockBasis.ELAPSED))));
        refused(sport(List.of(FULL, new Definition.Period("OTHER", null, 1, Definition.ClockBasis.NONE))));
        refused(sport(List.of(FULL), measure(Definition.ValueKind.DECIMAL, null)));
        refused(sport(List.of(FULL), measure(Definition.ValueKind.COUNT, null, "H9")));
        refused(new Definition.Participant(Definition.ParticipantType.INDIVIDUAL, List.of(UUID.randomUUID())));
        refused(new Definition.Participant(null, List.of()));
    }

    @Test
    void anOversizedDraftIsRefusedBeforeItIsKept() {
        Definition members = new Definition.Season(Collections.nCopies(501, UUID.randomUUID()));

        assertThatThrownBy(() -> CatalogRules.requireBounded(members)).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> CatalogRules.requireBounded(
                        sport(List.of(new Definition.Period("X".repeat(65), null, 1, Definition.ClockBasis.NONE)))))
                .isInstanceOf(Problem.class);
    }

    /** A value that holds a separator must not make two different definitions read the same. */
    @Test
    void differentDefinitionsHaveDifferentFields() {
        var joined = sport(List.of(new Definition.Period("A;1:B", null, null, Definition.ClockBasis.NONE)));
        var apart = sport(List.of(new Definition.Period("A", "1:B", null, Definition.ClockBasis.NONE)));

        assertThat(Definitions.fields(joined)).isNotEqualTo(Definitions.fields(apart));
    }
}
