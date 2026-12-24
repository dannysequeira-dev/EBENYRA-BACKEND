package com.ebenyra.marketcatalog.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.ParticipantOptions;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierKind;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SpecifierRule;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SportSchema;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TemplateBinding;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** What a market type and a template need before a revision of them can be used. */
public final class DefinitionRules {

    public static final int MAX_ITEMS = 50;

    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,63}");
    private static final Pattern NAME = Pattern.compile("[a-z][a-zA-Z0-9]{0,31}");

    private DefinitionRules() {}

    public static void requireCode(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw invalid("A code of upper-case letters, digits, '_' or '-' is required");
        }
    }

    public static void requireType(TypeSchema schema) {
        if (schema.participants() == null) {
            throw invalid("A type states which participants are selections");
        }
        bounded(schema.specifiers());
        distinctCodes(schema.outcomes());
        if (schema.participants() == ParticipantOptions.NONE
                && schema.outcomes().size() < 2) {
            throw invalid("A type without participant selections has at least two outcomes");
        }
        var names = new HashSet<String>();
        for (SpecifierRule rule : schema.specifiers()) {
            if (rule.name() == null || !NAME.matcher(rule.name()).matches() || !names.add(rule.name())) {
                throw invalid("Every specifier has a distinct name");
            }
            if (rule.kind() == null) {
                throw invalid("Every specifier states its kind");
            }
            if ((rule.kind() == SpecifierKind.DECIMAL)
                    != (rule.scale() != null && rule.scale() >= 0 && rule.scale() <= 4)) {
                throw invalid("A decimal, and only a decimal, states a scale of 0 to 4");
            }
            if (rule.unit() != null) {
                requireCode(rule.unit());
            }
            distinctCodes(rule.options());
            if ((rule.kind() == SpecifierKind.OPTION) != (rule.options().size() >= 2)) {
                throw invalid("An option, and only an option, lists at least two values");
            }
        }
    }

    public static void requireTemplate(TemplateBinding binding, TypeSchema type, SportSchema sport) {
        requireCode(binding.ruleContractId());
        if (binding.ruleContractVersion() < 1) {
            throw invalid("A settlement rule contract states its version");
        }
        distinctCodes(binding.periods());
        distinctCodes(binding.eventTypes());
        distinctCodes(binding.statistics());
        if (binding.periods().isEmpty()) {
            throw invalid("A template names at least one period");
        }
        if (!sport.elapsedByPeriod().keySet().containsAll(binding.periods())) {
            throw incompatible("A period is not of the sport revision");
        }
        boolean players = type.participants() == ParticipantOptions.PLAYERS || states(type, SpecifierKind.PLAYER);
        boolean sides = type.participants() == ParticipantOptions.SIDES || states(type, SpecifierKind.SIDE);
        for (var listed : List.of(
                new Listed(binding.eventTypes(), sport.eventTypes(), SpecifierKind.EVENT_TYPE),
                new Listed(binding.statistics(), sport.statistics(), SpecifierKind.STATISTIC))) {
            for (String code : listed.codes()) {
                SportSchema.Measure measure = listed.known().get(code);
                if (measure == null || !binding.periods().stream().allMatch(period -> sport.allows(measure, period))) {
                    throw incompatible("An event type or statistic is unknown or not allowed in a listed period");
                }
                boolean wholeEvent = "EVENT".equals(measure.subject());
                boolean notOfPlayers =
                        listed.kind() == SpecifierKind.STATISTIC ? !"INDIVIDUAL".equals(measure.subject()) : wholeEvent;
                if ((players && notOfPlayers) || (sides && wholeEvent)) {
                    throw incompatible("An event type or statistic is not measured on those participants");
                }
            }
            boolean conditioned = states(type, listed.kind());
            boolean alwaysStated =
                    type.specifiers().stream().anyMatch(rule -> rule.kind() == listed.kind() && rule.required());
            if (conditioned && listed.codes().isEmpty()) {
                throw incompatible("The type needs " + listed.kind() + " values that the template does not list");
            }
            // Without a specifier that says which one, two listed values would share one market identity.
            if (!alwaysStated && listed.codes().size() > 1) {
                throw incompatible(
                        "Several " + listed.kind() + " values need a required specifier that tells them apart");
            }
        }
        for (SpecifierRule rule : type.specifiers()) {
            if (rule.kind() == SpecifierKind.ELAPSED_INTERVAL
                    && !binding.periods().stream().allMatch(sport.elapsedByPeriod()::get)) {
                throw incompatible("A time condition needs periods with an elapsed clock");
            }
            // A unit with no listed statistic would be compared with nothing.
            if (rule.unit() != null
                    && (binding.statistics().isEmpty()
                            || !binding.statistics().stream()
                                    .allMatch(code -> rule.unit()
                                            .equals(sport.statistics().get(code).unit())))) {
                throw incompatible("A line has the unit of the statistics that the template lists");
            }
        }
    }

    private static boolean states(TypeSchema type, SpecifierKind kind) {
        return type.specifiers().stream().anyMatch(rule -> rule.kind() == kind);
    }

    private record Listed(List<String> codes, java.util.Map<String, SportSchema.Measure> known, SpecifierKind kind) {}

    private static void bounded(List<?> values) {
        if (values.size() > MAX_ITEMS) {
            throw invalid("A definition is bounded");
        }
    }

    private static void distinctCodes(List<String> codes) {
        bounded(codes);
        codes.forEach(DefinitionRules::requireCode);
        if (new HashSet<>(codes).size() != codes.size()) {
            throw invalid("A value is listed twice");
        }
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_DEFINITION", message);
    }

    private static Problem incompatible(String message) {
        return Problem.invalid("INCOMPATIBLE_DEFINITION", message);
    }
}
