package com.ebenyra.marketcatalog.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.FixtureFacts;
import com.ebenyra.marketcatalog.domain.core.valueobjects.Specifier;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierRule;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Checks stated conditions against a schema, normalizes them and encodes them into the specifier part of a market
 * identity. Numbers are exact decimals, never binary fractions.
 */
public final class Specifiers {

    private static final Pattern DECIMAL = Pattern.compile("-?\\d{1,7}(\\.\\d{1,9})?");
    private static final Pattern INTERVAL = Pattern.compile("(0|[1-9]\\d{0,4}),(0|[1-9]\\d{0,4})");

    private Specifiers() {}

    /** A value as it was stated. */
    public record Stated(String name, String value) {}

    public static List<Specifier> normalize(
            List<Stated> stated, TypeSchema type, TemplateBinding template, FixtureFacts fixture) {
        if (stated.size() > DefinitionRules.MAX_ITEMS) {
            throw invalid("Too many specifiers");
        }
        Map<String, SpecifierRule> rules =
                type.specifiers().stream().collect(Collectors.toMap(SpecifierRule::name, Function.identity()));
        List<Specifier> normalized = new ArrayList<>();
        for (Stated field : stated) {
            SpecifierRule rule = rules.get(field.name());
            if (rule == null) {
                throw invalid("An unknown specifier is stated");
            }
            if (normalized.stream().anyMatch(done -> done.name().equals(field.name()))) {
                throw invalid("A specifier is stated twice");
            }
            if (field.value() == null || field.value().length() > 64) {
                throw invalid("Every specifier has a value of at most 64 characters");
            }
            normalized.add(new Specifier(rule.name(), rule.kind(), value(rule, field.value(), template, fixture)));
        }
        if (type.specifiers().stream()
                .anyMatch(rule -> rule.required()
                        && normalized.stream().noneMatch(done -> done.name().equals(rule.name())))) {
            throw invalid("A required specifier is missing");
        }
        normalized.sort(Comparator.comparing(Specifier::name));
        if (encode(normalized).length() > 2000) {
            throw invalid("The specifiers together are too long");
        }
        return List.copyOf(normalized);
    }

    /** Every field with the length of its name and value, so that no two lists read the same. */
    public static String encode(List<Specifier> specifiers) {
        StringBuilder encoded = new StringBuilder();
        for (Specifier specifier : specifiers) {
            encoded.append(specifier.name().length())
                    .append(':')
                    .append(specifier.name())
                    .append(specifier.kind().name())
                    .append(':')
                    .append(specifier.value().length())
                    .append(':')
                    .append(specifier.value())
                    .append(';');
        }
        return encoded.toString();
    }

    private static String value(SpecifierRule rule, String value, TemplateBinding template, FixtureFacts fixture) {
        return switch (rule.kind()) {
            case DECIMAL -> decimal(rule, value);
            case BOOLEAN -> one(value, List.of("true", "false"));
            case OPTION -> one(value, rule.options());
            case EVENT_TYPE -> one(value, template.eventTypes());
            case STATISTIC -> one(value, template.statistics());
            case SIDE -> participant(value, fixture.sides());
            case PLAYER -> participant(value, fixture.players());
            case ELAPSED_INTERVAL -> interval(value);
        };
    }

    private static String decimal(SpecifierRule rule, String value) {
        if (!DECIMAL.matcher(value).matches()) {
            throw invalid("A line is a plain decimal");
        }
        BigDecimal number = new BigDecimal(value).stripTrailingZeros();
        if (number.scale() > rule.scale() || number.abs().compareTo(new BigDecimal("1000000")) > 0) {
            throw invalid("A line is outside the scale or range of the type");
        }
        // Every zero is the same zero.
        return number.signum() == 0 ? "0" : number.toPlainString();
    }

    private static String one(String value, List<String> allowed) {
        if (!allowed.contains(value)) {
            throw invalid("A value is not one that the schema allows");
        }
        return value;
    }

    private static String participant(String value, java.util.Set<UUID> allowed) {
        return allowed.stream()
                .map(UUID::toString)
                .filter(value::equals)
                .findFirst()
                .orElseThrow(() -> invalid("A participant is not of the fixture in that scope"));
    }

    private static String interval(String value) {
        var matcher = INTERVAL.matcher(value);
        if (!matcher.matches()) {
            throw invalid("A time window is two whole seconds, start,end");
        }
        int start = Integer.parseInt(matcher.group(1));
        int end = Integer.parseInt(matcher.group(2));
        if (start >= end || end > 86_400) {
            throw invalid("A time window starts before it ends, within a day");
        }
        return value;
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_SPECIFIERS", message);
    }
}
