package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.CanonicalStatement;
import com.ebenyra.platform.core.Digests;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A piece of evidence as it was submitted: a canonical statement bound to one incident and epoch.
 *
 * @param statement the statement, whose bytes are exactly those submitted
 * @param digest SHA-256 of those bytes
 */
public record SubmittedEvidence(
        UUID incident, RecoveryEpoch epoch, EvidenceItem item, CanonicalStatement statement, String digest) {

    private static final String PREFIX = "ebenyra-recovery-";

    /** A technical bound on the work that one submission can cause. */
    private static final int MAX_LENGTH = 65_536;

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._+-]{1,80}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._+-]{1,64}");
    private static final List<String> BINDING = List.of("incident", "epoch");
    private static final String FINDING = "finding";
    private static final List<String> OWNERS = List.of("wallet", "ledger");
    private static final String RUN_MODE = "RECOVERY";

    /** Reads one statement. The type line says what it is. */
    public static SubmittedEvidence parse(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_LENGTH) {
            throw EvidenceItem.invalid("The evidence is empty or too large");
        }
        List<String> lines = CanonicalStatement.lines(bytes);
        String type = lines.getFirst();
        return switch (type) {
            case PREFIX + "run/1" -> run(bytes, lines);
            case PREFIX + "quarantine/1" ->
                read(
                        bytes,
                        type,
                        List.of("category", "subject", "expected-operation", "intent-hash", "finding-id"),
                        fields -> new EvidenceItem.Quarantine(
                                name(fields, "category"),
                                name(fields, "subject"),
                                name(fields, "expected-operation"),
                                digest(fields, "intent-hash"),
                                name(fields, "finding-id")));
            case PREFIX + "reassertion/1" ->
                read(
                        bytes,
                        type,
                        List.of("owner", "operation", "step", "outcome"),
                        fields -> new EvidenceItem.ReassertionStep(
                                owner(fields),
                                name(fields, "operation"),
                                name(fields, "step"),
                                choice(fields, "outcome", EvidenceItem.ReassertionStep.Outcome.values())));
            case PREFIX + "reassertion-pass/1" ->
                read(
                        bytes,
                        type,
                        List.of("pass", "progressed", "escalations", "escalations-digest"),
                        fields -> new EvidenceItem.ReassertionPass(
                                Math.toIntExact(number(fields, "pass")),
                                number(fields, "progressed"),
                                number(fields, "escalations"),
                                digest(fields, "escalations-digest")));
            case PREFIX + "escalation/1" ->
                read(
                        bytes,
                        type,
                        List.of("escalation-id", "owner", "operation", "step", "reason"),
                        fields -> new EvidenceItem.Escalation(
                                name(fields, "escalation-id"),
                                owner(fields),
                                name(fields, "operation"),
                                name(fields, "step"),
                                name(fields, "reason")));
            case PREFIX + "escalation-review/1" ->
                read(
                        bytes,
                        type,
                        List.of("escalation-id", "disposition"),
                        fields -> new EvidenceItem.EscalationReview(
                                name(fields, "escalation-id"), name(fields, "disposition")));
            default -> throw EvidenceItem.invalid("No such kind of evidence");
        };
    }

    private static SubmittedEvidence run(byte[] bytes, List<String> lines) {
        List<String> names =
                new ArrayList<>(List.of("scope", "run-id", "mode", "checkpoint-sequence", "status", "run-digest"));
        // The type line, the binding and the fixed fields come first; every further line is a finding.
        int findings = lines.size() - 1 - BINDING.size() - names.size();
        for (int i = 0; i < findings; i++) {
            names.add(FINDING);
        }
        return read(bytes, lines.getFirst(), names, fields -> {
            if (!RUN_MODE.equals(fields.value("mode"))) {
                throw EvidenceItem.invalid("Only a recovery run is evidence of a recovery");
            }
            String scope = fields.value("scope");
            if (!SCOPE.matcher(scope).matches()) {
                throw EvidenceItem.invalid("A scope is up to 80 letters, digits and . _ + -");
            }
            return new EvidenceItem.Run(
                    scope,
                    name(fields, "run-id"),
                    new CheckpointSequence(number(fields, "checkpoint-sequence")),
                    choice(fields, "status", EvidenceItem.RunStatus.values()),
                    digest(fields, "run-digest"),
                    fields.fields().stream()
                            .filter(field -> FINDING.equals(field.name()))
                            .map(CanonicalStatement.Field::value)
                            .toList());
        });
    }

    private interface Reader {
        EvidenceItem read(CanonicalStatement statement);
    }

    private static SubmittedEvidence read(byte[] bytes, String type, List<String> names, Reader reader) {
        List<String> all = new ArrayList<>(BINDING);
        all.addAll(names);
        CanonicalStatement statement = CanonicalStatement.parse(bytes, type, all);
        UUID incident;
        try {
            incident = UUID.fromString(statement.value("incident"));
        } catch (IllegalArgumentException e) {
            throw EvidenceItem.invalid("The incident is not an identifier");
        }
        if (!incident.toString().equals(statement.value("incident"))) {
            throw EvidenceItem.invalid("The incident is not an identifier");
        }
        return new SubmittedEvidence(
                incident,
                new RecoveryEpoch(number(statement, "epoch")),
                reader.read(statement),
                statement,
                Digests.sha256Hex(bytes));
    }

    private static long number(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NUMBER.matcher(value).matches()) {
            throw EvidenceItem.invalid("A number has no sign and no leading zero");
        }
        return Long.parseLong(value);
    }

    private static String digest(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!DIGEST.matcher(value).matches()) {
            throw EvidenceItem.invalid("A digest is 64 lowercase hexadecimal characters");
        }
        return value;
    }

    /** A value that becomes part of a key or a list, so it holds neither separator. */
    private static String name(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!NAME.matcher(value).matches()) {
            throw EvidenceItem.invalid("A name is up to 64 letters, digits and . _ + -");
        }
        return value;
    }

    private static String owner(CanonicalStatement statement) {
        String value = statement.value("owner");
        if (!OWNERS.contains(value)) {
            throw EvidenceItem.invalid("An owner is wallet or ledger");
        }
        return value;
    }

    private static <E extends Enum<E>> E choice(CanonicalStatement statement, String name, E[] values) {
        String text = statement.value(name);
        for (E value : values) {
            if (value.name().equals(text)) {
                return value;
            }
        }
        throw EvidenceItem.invalid("Unknown value of " + name);
    }
}
