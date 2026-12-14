package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.exceptions.Problem;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The exact bytes that a signature covers. One statement has one encoding: a type line, then one
 * {@code key=value} line per field in the order its type fixes, each ended by a line feed. Reading
 * renders the fields again and requires the same bytes, so that what was verified is what is acted on.
 */
public record CanonicalStatement(String type, List<Field> fields) {

    public record Field(String name, String value) {}

    /** A kind and its version, as in {@code ebenyra-recovery-approval/1}. */
    private static final Pattern TYPE = Pattern.compile("[a-z0-9-]{1,64}/[0-9]{1,4}");

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._:+-]{1,128}");

    public CanonicalStatement {
        if (type == null || !TYPE.matcher(type).matches()) {
            throw malformed();
        }
        fields = List.copyOf(fields);
        fields.forEach(field -> {
            requireToken(field.name());
            requireToken(field.value());
        });
    }

    private static void requireToken(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw malformed();
        }
    }

    private static Problem malformed() {
        return Problem.invalid("MALFORMED_STATEMENT", "The statement is not in its canonical form");
    }

    public byte[] bytes() {
        StringBuilder text = new StringBuilder(type).append('\n');
        fields.forEach(field ->
                text.append(field.name()).append('=').append(field.value()).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Reads a statement that must be of the given type and carry exactly the given fields in that
     * order. Anything else, including a missing, extra or repeated field, is refused.
     */
    public static CanonicalStatement parse(byte[] bytes, String type, List<String> names) {
        String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n", -1);
        if (lines.length != names.size() + 2 || !lines[0].equals(type) || !lines[lines.length - 1].isEmpty()) {
            throw malformed();
        }
        List<Field> fields = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String line = lines[i + 1];
            int equals = line.indexOf('=');
            if (equals < 0 || !line.substring(0, equals).equals(names.get(i))) {
                throw malformed();
            }
            fields.add(new Field(names.get(i), line.substring(equals + 1)));
        }
        CanonicalStatement statement = new CanonicalStatement(type, fields);
        if (!Arrays.equals(statement.bytes(), bytes)) {
            throw malformed();
        }
        return statement;
    }

    /** The lines of a statement whose number of fields its reader has yet to learn. */
    public static List<String> lines(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8).lines().toList();
    }

    public String value(String name) {
        return fields.stream()
                .filter(field -> field.name().equals(name))
                .map(Field::value)
                .findFirst()
                .orElseThrow(CanonicalStatement::malformed);
    }
}
