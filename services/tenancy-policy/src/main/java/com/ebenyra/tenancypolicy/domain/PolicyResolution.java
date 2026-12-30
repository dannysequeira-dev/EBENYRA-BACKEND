package com.ebenyra.tenancypolicy.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Typed resolution as a pure function of the statements in force (F012-05). */
public final class PolicyResolution {

    private PolicyResolution() {}

    public static EffectivePolicy resolve(List<Statement> statements) {
        TreeMap<String, String> values = new TreeMap<>();
        TreeMap<String, String> sources = new TreeMap<>();
        List<String> unresolved = new ArrayList<>();
        for (PolicyKey key : PolicyKey.values()) {
            List<Statement> stated = statements.stream()
                    .filter(statement -> statement.key() == key)
                    .sorted(Comparator.comparing(Statement::level).thenComparing(Statement::bundle))
                    .toList();
            boolean requiredSilent = key.requiredLevel()
                    .map(level -> stated.stream().noneMatch(statement -> statement.level() == level))
                    .orElse(false);
            if (stated.isEmpty() || requiredSilent) {
                if (key.mandatory() || !stated.isEmpty()) {
                    unresolved.add(key.key());
                }
                continue;
            }
            Optional<String> value = combine(key.combine(), stated);
            if (value.isEmpty()) {
                unresolved.add(key.key());
                continue;
            }
            values.put(key.key(), value.get());
            sources.put(
                    key.key(),
                    stated.stream()
                            .map(statement -> statement.bundle() + "@" + statement.version())
                            .collect(Collectors.joining(",")));
        }
        unresolved.sort(Comparator.naturalOrder());
        Map<String, String> digested = new TreeMap<>();
        digested.put("registryVersion", Integer.toString(PolicyKey.REGISTRY_VERSION));
        values.forEach((key, value) -> {
            digested.put("value." + key, value);
            digested.put("source." + key, sources.get(key));
        });
        for (int i = 0; i < unresolved.size(); i++) {
            digested.put("unresolved." + i, unresolved.get(i));
        }
        return new EffectivePolicy(values, sources, unresolved, Canonical.digest(digested));
    }

    private static Optional<String> combine(Combine combine, List<Statement> stated) {
        List<String> values = stated.stream().map(Statement::value).toList();
        return switch (combine) {
            case INTERSECT -> {
                TreeSet<String> common = members(values.getFirst());
                values.forEach(value -> common.retainAll(members(value)));
                yield common.isEmpty() ? Optional.empty() : Optional.of(String.join(",", common));
            }
            case ANY_REQUIRES -> Optional.of(Boolean.toString(values.contains("true")));
            case ALL_PERMIT -> Optional.of(Boolean.toString(values.contains("true") && !values.contains("false")));
            case MINIMUM -> values.stream().min(Comparator.comparingInt(Integer::parseInt));
            // The assurance levels AAL1 to AAL3 order as text.
            case MAXIMUM -> values.stream().max(Comparator.naturalOrder());
            case NEAREST -> Optional.of(values.getLast());
            case BINDING -> values.stream().distinct().count() == 1 ? Optional.of(values.getFirst()) : Optional.empty();
        };
    }

    private static TreeSet<String> members(String value) {
        return new TreeSet<>(Arrays.asList(value.split(",")));
    }

    /** True where the value states something that its operator would ignore as wider than a higher level. */
    public static boolean widens(PolicyKey key, String lower, List<String> higher) {
        if (higher.isEmpty()) {
            return false;
        }
        return switch (key.combine()) {
            case INTERSECT -> higher.stream().anyMatch(above -> !members(above).containsAll(members(lower)));
            case ANY_REQUIRES -> "false".equals(lower) && higher.contains("true");
            case ALL_PERMIT -> "true".equals(lower) && higher.contains("false");
            case MINIMUM -> higher.stream().anyMatch(above -> Integer.parseInt(lower) > Integer.parseInt(above));
            case MAXIMUM -> higher.stream().anyMatch(above -> lower.compareTo(above) < 0);
            case BINDING -> higher.stream().anyMatch(above -> !above.equals(lower));
            case NEAREST -> false;
        };
    }
}
