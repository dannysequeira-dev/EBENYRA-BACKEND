package com.ebenyra.tenancypolicy.domain;

import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The result of a resolution. The digest is the policy version that other services name.
 *
 * @param values the resolved value of each key, by key name
 * @param sources for each resolved key, the statements it came from as {@code bundle@version}
 * @param unresolved the keys that are mandatory or required and have no usable value
 */
public record EffectivePolicy(
        SortedMap<String, String> values, SortedMap<String, String> sources, List<String> unresolved, String digest) {

    public EffectivePolicy {
        values = new TreeMap<>(values);
        sources = new TreeMap<>(sources);
        unresolved = List.copyOf(unresolved);
    }

    @Override
    public SortedMap<String, String> values() {
        return new TreeMap<>(values);
    }

    @Override
    public SortedMap<String, String> sources() {
        return new TreeMap<>(sources);
    }

    public Map<String, String> fields() {
        Map<String, String> fields = new TreeMap<>();
        fields.put("digest", digest);
        fields.put("registryVersion", Integer.toString(PolicyKey.REGISTRY_VERSION));
        values.forEach((key, value) -> fields.put("value." + key, value));
        for (int i = 0; i < unresolved.size(); i++) {
            fields.put("unresolved." + i, unresolved.get(i));
        }
        return fields;
    }
}
