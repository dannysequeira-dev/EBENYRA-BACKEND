package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A characterization document compared with a file below {@code src/test/resources/goldens}. Run with
 * {@code -Debenyra.goldens.write=true} to write the files; otherwise they are compared and a missing file fails.
 *
 * <p>Only what can not repeat is replaced: identifiers, fingerprints, instants, correlation identifiers and recovery
 * epochs. An identifier keeps its identity: the same value has the same placeholder throughout one document. Object
 * keys are sorted. Arrays keep their order unless the caller names them as ordered by a random identifier.
 */
final class Goldens {

    private static final Path ROOT = Path.of("src", "test", "resources", "goldens");
    private static final boolean WRITE = Boolean.getBoolean("ebenyra.goldens.write");

    private static final Pattern VOLATILE = Pattern.compile(
            "(?<uuid>[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})"
                    + "|(?<hash>(?<![0-9a-f])[0-9a-f]{64}(?![0-9a-f]))"
                    + "|(?<instant>\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d(?::\\d\\d(?:\\.\\d+)?)?(?:Z|[+-]\\d\\d(?::?\\d\\d)?))");

    /** Fingerprints that a test states itself, such as sixty-four times one digit, are kept as they are. */
    private static final Pattern CONSTANT = Pattern.compile("(.)\\1*");

    /** The recovery epoch is shared by every test class of the JVM, so it depends on what ran before. */
    private static final Set<String> EPOCH_FIELDS = Set.of("epoch", "blockedEpoch", "leaseEpoch");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Entry(String label, JsonNode value, Set<String> unordered) {}

    private final String name;
    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> labels = new TreeSet<>();
    private final List<String> unexpected = new ArrayList<>();

    Goldens(String name) {
        this.name = name;
    }

    /**
     * @param unordered names of array fields, at any depth, whose order comes from a random identifier; an empty name
     *     stands for the value itself
     */
    void add(String label, Object value, String... unordered) {
        assertThat(labels.add(label)).as("duplicate label " + label).isTrue();
        entries.add(new Entry(label, JSON.valueToTree(value), Set.of(unordered)));
    }

    /** One HTTP answer, after proving that it is the case that the label says it is. */
    void http(String label, int status, String code, Kernel.Response response, String... unordered) {
        String found = response.body().isObject() ? response.text("code") : null;
        if (response.status() != status || (code != null && !code.equals(found))) {
            // Reported together by verify(), so that one run shows every case that is not what it claims to be.
            unexpected.add(label + ": expected " + status + " " + code + " but was " + response.status() + " "
                    + response.body());
        }
        ObjectNode entry = JSON.createObjectNode();
        entry.put("status", response.status());
        entry.set("body", response.body().isMissingNode() ? JSON.valueToTree("<empty>") : response.body());
        add(label, entry, unordered);
    }

    void verify() {
        assertThat(unexpected)
                .as("cases of " + name + " that did not happen as labelled")
                .isEmpty();
        Map<String, String> known = new HashMap<>();
        // Identifiers that stand at an ordered position are named first, so that they can order the unordered arrays
        // even when the reference comes later in the document than the array.
        entries.forEach(entry -> learn("", entry.value(), entry.unordered(), known));
        ObjectNode document = JSON.createObjectNode();
        for (Entry entry : entries) {
            document.set(entry.label(), normalize("", entry.value(), entry.unordered(), known));
        }
        String actual = JSON.writerWithDefaultPrettyPrinter()
                        .writeValueAsString(document)
                        .replace("\r\n", "\n")
                + "\n";
        Path golden = ROOT.resolve(name + ".json");
        try {
            if (WRITE) {
                Files.createDirectories(golden.getParent());
                Files.writeString(golden, actual, StandardCharsets.UTF_8);
                return;
            }
            assertThat(golden)
                    .as("missing golden file; see Goldens for how to write it")
                    .exists();
            Path seen = Path.of("target", "goldens-actual", name + ".json");
            Files.createDirectories(seen.getParent());
            Files.writeString(seen, actual, StandardCharsets.UTF_8);
            assertThat(actual)
                    .as("behaviour differs from " + golden)
                    .isEqualTo(Files.readString(golden, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void learn(String field, JsonNode node, Set<String> unordered, Map<String, String> known) {
        if (node.isObject()) {
            new TreeSet<>(node.propertyNames())
                    .forEach(property -> learn(property, node.get(property), unordered, known));
        } else if (node.isArray()) {
            if (!unordered.contains(field)) {
                node.forEach(element -> learn(field, element, unordered, known));
            }
        } else if (node.isString()) {
            replace(node.asString(), known);
        }
    }

    private JsonNode normalize(String field, JsonNode node, Set<String> unordered, Map<String, String> known) {
        if (node.isObject()) {
            ObjectNode sorted = JSON.createObjectNode();
            for (String property : new TreeSet<>(node.propertyNames())) {
                sorted.set(property, normalize(property, node.get(property), unordered, known));
            }
            return sorted;
        }
        if (node.isArray()) {
            List<JsonNode> elements = new ArrayList<>();
            node.forEach(elements::add);
            if (unordered.contains(field)) {
                // Identifiers seen earlier order the elements; those not seen yet all look alike.
                elements.sort(Comparator.comparing(element -> shape(element, known)));
            }
            ArrayNode array = JSON.createArrayNode();
            elements.forEach(element -> array.add(normalize(field, element, unordered, known)));
            return array;
        }
        if (EPOCH_FIELDS.contains(field) && node.isNumber()) {
            return JSON.valueToTree("<epoch>");
        }
        if (node.isString()) {
            return JSON.valueToTree(replace(node.asString(), known));
        }
        return node;
    }

    private static String shape(JsonNode node, Map<String, String> known) {
        if (node.isObject()) {
            StringBuilder text = new StringBuilder("{");
            for (String property : new TreeSet<>(node.propertyNames())) {
                text.append(property)
                        .append('=')
                        .append(shape(node.get(property), known))
                        .append(';');
            }
            return text.append('}').toString();
        }
        if (node.isArray()) {
            List<String> elements = new ArrayList<>();
            node.forEach(element -> elements.add(shape(element, known)));
            elements.sort(Comparator.naturalOrder());
            return elements.toString();
        }
        return VOLATILE.matcher(node.toString())
                .replaceAll(match -> Matcher.quoteReplacement(known.getOrDefault(match.group(), "?")));
    }

    private static String replace(String text, Map<String, String> known) {
        Matcher matcher = VOLATILE.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String found = matcher.group();
            String placeholder;
            if (matcher.group("instant") != null) {
                placeholder = "<instant>";
            } else if (matcher.group("hash") != null && CONSTANT.matcher(found).matches()) {
                placeholder = found;
            } else {
                String kind = matcher.group("uuid") != null ? "uuid" : "hash";
                placeholder = known.get(found);
                if (placeholder == null) {
                    long ordinal = known.values().stream()
                                    .filter(value -> value.startsWith("<" + kind))
                                    .count()
                            + 1;
                    placeholder = "<" + kind + "-" + ordinal + ">";
                    known.put(found, placeholder);
                }
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(placeholder));
        }
        return matcher.appendTail(result).toString();
    }
}
