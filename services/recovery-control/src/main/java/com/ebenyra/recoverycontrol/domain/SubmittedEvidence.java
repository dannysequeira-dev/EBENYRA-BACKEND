package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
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

    /**
     * A technical bound on the work that one submission can cause. A finding of a run takes about 175 bytes, so a run
     * of {@code RecoveryRunEvidence.MAX_FINDINGS} (5,000) findings stays below it.
     */
    private static final int MAX_LENGTH = EvidenceLimits.MAX_STATEMENT_BYTES;

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._+-]{1,80}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._+-]{1,64}");
    private static final List<String> BINDING = List.of("incident", "epoch");
    private static final String FINDING = "finding";
    private static final String FINDING_KIND = "finding-kind";
    private static final String FINDING_PROPOSAL = "finding-proposal";
    private static final Pattern KIND = Pattern.compile("[A-Z_]{1,40}");
    /** The digest of the proposal, or a dash when no quarantine can stand for the finding. */
    private static final Pattern PROPOSAL = Pattern.compile("-|[0-9a-f]{64}");

    private static final List<String> OWNERS = List.of("wallet", "ledger");
    private static final List<String> STEPS = List.of(
            "WALLET_VERIFY",
            "WALLET_HOLD",
            "WALLET_BIND",
            "LEDGER_POST",
            "LEDGER_REVERSE",
            "WALLET_CAPTURE",
            "WALLET_CREDIT",
            "WALLET_RELEASE",
            "DONE");
    private static final String RUN_MODE = "RECOVERY";

    /** Reads one statement that is being submitted. The type line says what it is. A {@code run/1} is refused. */
    public static SubmittedEvidence parse(byte[] bytes) {
        return parse(bytes, false);
    }

    /**
     * Reads a statement that was kept earlier. A {@code run/1} that an earlier version kept is read as a legacy run:
     * it states no sequence and no counters, and it never counts. It is never read as a {@code run/2}.
     */
    public static SubmittedEvidence parseStored(byte[] bytes) {
        return parse(bytes, true);
    }

    private static SubmittedEvidence parse(byte[] bytes, boolean stored) {
        if (bytes.length == 0 || bytes.length > MAX_LENGTH) {
            throw EvidenceItem.invalid("The evidence is empty or too large");
        }
        List<String> lines = CanonicalStatement.lines(bytes);
        String type = lines.getFirst();
        return switch (type) {
            case PREFIX + "run/3" -> run(bytes, lines, 3);
            // Version 2 states no pending operations: it is kept and read, and never counts as having read them.
            case PREFIX + "run/2" -> run(bytes, lines, 2);
            // Version 1 stated no run sequence and no counters, so nothing orders its runs and nothing says what
            // it left unexamined. A submission of it is refused; one that was kept is read, and never counts.
            case PREFIX + "run/1" -> {
                if (!stored) {
                    throw EvidenceItem.invalid(
                            "A run is stated as ebenyra-recovery-run/2; version 1 is no longer kept");
                }
                yield run(bytes, lines, 1);
            }
            // Version 2 added the scope; the earlier field set is no longer read.
            case PREFIX + "quarantine/2" ->
                read(
                        bytes,
                        type,
                        List.of("category", "subject", "expected-operation", "intent-hash", "finding-id", "scope"),
                        fields -> new EvidenceItem.Quarantine(
                                name(fields, "category"),
                                name(fields, "subject"),
                                name(fields, "expected-operation"),
                                digest(fields, "intent-hash"),
                                name(fields, "finding-id"),
                                scope(fields)));
            case PREFIX + "quarantine-applied/1" ->
                read(
                        bytes,
                        type,
                        List.of("finding-id", "proposal"),
                        fields -> new EvidenceItem.QuarantineApplied(
                                name(fields, "finding-id"), digest(fields, "proposal")));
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
                        List.of("pass", "scope", "progressed", "retrying", "escalations", "escalations-digest"),
                        fields -> new EvidenceItem.ReassertionPass(
                                Math.toIntExact(number(fields, "pass")),
                                passScope(fields),
                                number(fields, "progressed"),
                                number(fields, "retrying"),
                                number(fields, "escalations"),
                                digest(fields, "escalations-digest")));
            // Version 2 adds the inventory of unfinished operations. Version 1 says nothing of them; it is read as it
            // always was and it is never read as a pass that examined operations.
            case PREFIX + "reassertion-pass/2" ->
                read(
                        bytes,
                        type,
                        List.of(
                                "pass",
                                "scope",
                                "progressed",
                                "retrying",
                                "escalations",
                                "escalations-digest",
                                "inventory-count",
                                "inventory-digest",
                                "unfinished-after",
                                "examined"),
                        SubmittedEvidence::inventoryPass);
            case PREFIX + "operation/1" ->
                read(
                        bytes,
                        type,
                        List.of(
                                "pass",
                                "operation",
                                "scope",
                                "type",
                                "step-before",
                                "step-after",
                                "class",
                                "receipts-digest"),
                        fields -> new EvidenceItem.ReassertionOperation(
                                Math.toIntExact(number(fields, "pass")),
                                name(fields, "operation"),
                                scope(fields),
                                kind(fields, "type"),
                                step(fields, "step-before"),
                                step(fields, "step-after"),
                                choice(fields, "class", EvidenceItem.ReassertionOperation.OperationClass.values()),
                                digest(fields, "receipts-digest")));
            case PREFIX + "escalation-resolution/1" ->
                read(
                        bytes,
                        type,
                        List.of("escalation-id", "pass"),
                        fields -> new EvidenceItem.EscalationResolution(
                                name(fields, "escalation-id"), Math.toIntExact(number(fields, "pass"))));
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

    private static final List<String> COUNTERS =
            List.of("consistent", "in-flight", "uncertain", "inconclusive", "discrepant", "orphans", "finding-count");

    private static SubmittedEvidence run(byte[] bytes, List<String> lines, int version) {
        List<String> names =
                new ArrayList<>(List.of("scope", "run-id", "mode", "checkpoint-sequence", "status", "run-digest"));
        if (version >= 2) {
            names.add("run-sequence");
            names.addAll(COUNTERS);
        }
        if (version == 3) {
            names.add("pending-operations");
            names.add("pending-operations-digest");
        }
        // The type line, the binding and the fixed fields come first; every further line belongs to a finding,
        // which is three lines: its identifier, its kind and its quarantine proposal.
        int rest = lines.size() - 1 - BINDING.size() - names.size();
        if (rest < 0 || rest % 3 != 0) {
            throw EvidenceItem.invalid("A finding states its identifier, its kind and its quarantine proposal");
        }
        for (int i = 0; i < rest / 3; i++) {
            names.add(FINDING);
            names.add(FINDING_KIND);
            names.add(FINDING_PROPOSAL);
        }
        return read(bytes, lines.getFirst(), names, fields -> {
            if (!RUN_MODE.equals(fields.value("mode"))) {
                throw EvidenceItem.invalid("Only a recovery run is evidence of a recovery");
            }
            String scope = fields.value("scope");
            if (!SCOPE.matcher(scope).matches()) {
                throw EvidenceItem.invalid("A scope is up to 80 letters, digits and . _ + -");
            }
            List<EvidenceItem.Run.Finding> findings = findings(fields);
            long sequence = 0;
            EvidenceItem.Run.Counters counters = null;
            EvidenceItem.Run.Pending pending = null;
            if (version >= 2) {
                sequence = number(fields, "run-sequence");
                if (sequence < 1) {
                    throw EvidenceItem.invalid("A run sequence is a ticket and starts at 1");
                }
                counters = new EvidenceItem.Run.Counters(
                        number(fields, "consistent"),
                        number(fields, "in-flight"),
                        number(fields, "uncertain"),
                        number(fields, "inconclusive"),
                        number(fields, "discrepant"),
                        number(fields, "orphans"));
                if (number(fields, "finding-count") != findings.size()) {
                    throw EvidenceItem.invalid("The finding count is not the number of findings");
                }
                if (version == 3) {
                    pending = new EvidenceItem.Run.Pending(
                            number(fields, "pending-operations"), digest(fields, "pending-operations-digest"));
                }
            }
            return new EvidenceItem.Run(
                    scope,
                    name(fields, "run-id"),
                    sequence,
                    new CheckpointSequence(number(fields, "checkpoint-sequence")),
                    choice(fields, "status", EvidenceItem.RunStatus.values()),
                    digest(fields, "run-digest"),
                    counters,
                    findings.size(),
                    findings,
                    pending);
        });
    }

    private static List<EvidenceItem.Run.Finding> findings(CanonicalStatement statement) {
        List<CanonicalStatement.Field> fields = statement.fields();
        List<EvidenceItem.Run.Finding> findings = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            if (!FINDING.equals(fields.get(i).name())) {
                continue;
            }
            String id = fields.get(i).value();
            String kind = fields.get(i + 1).value();
            String proposal = fields.get(i + 2).value();
            if (!NAME.matcher(id).matches()) {
                throw EvidenceItem.invalid("A name is up to 64 letters, digits and . _ + -");
            }
            if (!KIND.matcher(kind).matches() || !PROPOSAL.matcher(proposal).matches()) {
                throw EvidenceItem.invalid("A finding has a kind and a proposal in the one canonical form");
            }
            findings.add(new EvidenceItem.Run.Finding(id, kind, proposal));
        }
        return findings;
    }

    /**
     * A pass/2. A pass that applied nothing and has nothing to retry is a finished pass, and a finished pass examined
     * every operation that it began with: the database checks the same. Transactions counts an operation that it must
     * read again as a step to retry.
     */
    private static EvidenceItem inventoryPass(CanonicalStatement fields) {
        EvidenceItem.ReassertionPass pass = new EvidenceItem.ReassertionPass(
                Math.toIntExact(number(fields, "pass")),
                passScope(fields),
                number(fields, "progressed"),
                number(fields, "retrying"),
                number(fields, "escalations"),
                digest(fields, "escalations-digest"),
                new EvidenceItem.ReassertionPass.Examination(
                        number(fields, "inventory-count"),
                        digest(fields, "inventory-digest"),
                        number(fields, "unfinished-after"),
                        number(fields, "examined")));
        if (pass.progressed() == 0
                && pass.retrying() == 0
                && !pass.examination().complete()) {
            throw EvidenceItem.invalid(
                    "A pass that applied nothing and retries nothing examined every operation that it began with");
        }
        return pass;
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

    private static String scope(CanonicalStatement statement) {
        String value = statement.value("scope");
        if (!SCOPE.matcher(value).matches()) {
            throw EvidenceItem.invalid("A scope is up to 80 letters, digits and . _ + -");
        }
        return value;
    }

    /** {@code ALL} or one scope. */
    private static String passScope(CanonicalStatement statement) {
        String value = statement.value("scope");
        if (!value.equals(EvidenceItem.ReassertionPass.ALL)
                && !SCOPE.matcher(value).matches()) {
            throw EvidenceItem.invalid("A pass covers ALL or one scope");
        }
        return value;
    }

    /** A type of an operation, in the form of a finding kind: capital letters and underscores. */
    private static String kind(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!KIND.matcher(value).matches()) {
            throw EvidenceItem.invalid("A type is up to 40 capital letters and underscores");
        }
        return value;
    }

    /** A step of the saga of Transactions, or {@code DONE}. */
    private static String step(CanonicalStatement statement, String name) {
        String value = statement.value(name);
        if (!STEPS.contains(value)) {
            throw EvidenceItem.invalid("An operation is at a step of its saga");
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
