package com.ebenyra.marketcatalog.domain.core.policies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.FixtureFacts;
import com.ebenyra.marketcatalog.domain.core.valueobjects.ParticipantOptions;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierRule;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SpecifiersTest {

    private static final UUID SIDE = UUID.randomUUID();
    private static final FixtureFacts FIXTURE =
            new FixtureFacts(UUID.randomUUID(), 1, "SCHEDULED", UUID.randomUUID(), 1, Set.of(SIDE), Set.of());
    private static final TypeSchema TYPE = new TypeSchema(
            List.of(
                    new SpecifierRule("line", SpecifierKind.DECIMAL, true, 2, null, null),
                    new SpecifierRule("side", SpecifierKind.SIDE, false, null, null, null),
                    new SpecifierRule("window", SpecifierKind.ELAPSED_INTERVAL, false, null, null, null)),
            ParticipantOptions.NONE,
            List.of("OVER", "UNDER"));
    private static final TemplateBinding TEMPLATE = new TemplateBinding(
            UUID.randomUUID(), 1, FIXTURE.sportId(), 1, List.of("FULL"), List.of(), List.of(), "RULE", 1);

    private static String key(Specifiers.Stated... fields) {
        return Specifiers.encode(Specifiers.normalize(List.of(fields), TYPE, TEMPLATE, FIXTURE));
    }

    private static Specifiers.Stated line(String value) {
        return new Specifiers.Stated("line", value);
    }

    /** Any order of fields and any representation of the same number is one identity; another number is not. */
    @Test
    void theKeyDependsOnTheValuesAlone() {
        Random random = new Random(11);
        for (int run = 0; run < 500; run++) {
            BigDecimal value = BigDecimal.valueOf(random.nextInt(200_001) - 100_000, 2);
            List<Specifiers.Stated> fields = new ArrayList<>(List.of(
                    line(value.toPlainString()),
                    new Specifiers.Stated("side", SIDE.toString()),
                    new Specifiers.Stated("window", "0,1200")));
            String expected = key(fields.toArray(Specifiers.Stated[]::new));
            Collections.shuffle(fields, random);
            fields.replaceAll(field ->
                    field.name().equals("line") ? line(value.setScale(4).toPlainString()) : field);
            assertThat(key(fields.toArray(Specifiers.Stated[]::new))).isEqualTo(expected);
            assertThat(key(line(value.add(new BigDecimal("0.01")).toPlainString())))
                    .isNotEqualTo(key(line(value.toPlainString())));
        }
        assertThat(key(line("2.50"))).isEqualTo(key(line("2.5")));
        assertThat(key(line("2.5"))).isNotEqualTo(key(line("3.5")));
        assertThat(key(line("-0.00"))).isEqualTo(key(line("0")));
        assertThat(key(line("-2.5"))).isNotEqualTo(key(line("2.5")));
    }

    @Test
    void whatTheSchemaDoesNotAllowIsRefused() {
        for (Specifiers.Stated[] fields : new Specifiers.Stated[][] {
            {},
            {line("2.555")},
            {line("1e3")},
            {line("9999999")},
            {line("1"), line("1")},
            {line("1"), new Specifiers.Stated("colour", "red")},
            {line("1"), new Specifiers.Stated("side", UUID.randomUUID().toString())},
            {line("1"), new Specifiers.Stated("window", "1200,1200")},
            {line("1"), new Specifiers.Stated("window", "0,100000")}
        }) {
            assertThatThrownBy(() -> key(fields)).isInstanceOf(Problem.class);
        }
    }
}
