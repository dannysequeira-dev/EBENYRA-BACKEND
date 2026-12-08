package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.Problem;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What an incident restores: some databases from one registered checkpoint, or nothing at all, and optionally the
 * scopes (a {@code tenant.book} each) that the operator says the recovery runs must cover.
 *
 * <p>The scope list is what the operator declares, not what exists: the control plane has no authoritative source of
 * the scopes (ADR-022, option 1 only). It is signed into the evidence digest, so both authorities attest to it, and
 * eligibility then requires a counting newest run for every scope in it.
 *
 * @param checkpoint {@link CheckpointSequence#NONE} when nothing is restored
 * @param checkpointDigest the manifest digest of the checkpoint, or {@code -}
 * @param scopes the declared scopes in code unit order without duplicates; empty when none was declared, which is not
 *     the same as a list that names nothing
 */
public record RestoreDeclaration(
        CheckpointSequence checkpoint, String checkpointDigest, Set<Participant> restored, List<String> scopes) {

    /** What stands where there is no value. */
    public static final String ABSENT = "-";

    /** How the incident view and the runbook name a declaration without a scope list. */
    public static final String UNDECLARED = "UNDECLARED";

    public static final String DECLARED = "DECLARED";

    /** A technical bound on the work of one declaration and of one eligibility check. Not an approved value. */
    public static final int MAX_SCOPES = 200;

    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._+-]{1,80}");

    public RestoreDeclaration {
        // In the declaration order of the participants, so that the same set has one text.
        restored = Collections.unmodifiableSet(
                restored.isEmpty() ? EnumSet.noneOf(Participant.class) : EnumSet.copyOf(restored));
        if (checkpoint.equals(CheckpointSequence.NONE) != restored.isEmpty()
                || restored.isEmpty() != ABSENT.equals(checkpointDigest)) {
            throw new IllegalArgumentException("A restore names a checkpoint and its databases, or neither");
        }
        scopes = List.copyOf(scopes);
        if (!scopes.isEmpty() && restored.isEmpty()) {
            throw new IllegalArgumentException("Scopes are declared only together with a restore");
        }
        if (!scopes.equals(sorted(scopes)) || new HashSet<>(scopes).size() != scopes.size()) {
            throw new IllegalArgumentException("Declared scopes are sorted and without duplicates");
        }
    }

    public RestoreDeclaration(CheckpointSequence checkpoint, String checkpointDigest, Set<Participant> restored) {
        this(checkpoint, checkpointDigest, restored, List.of());
    }

    public static RestoreDeclaration nothing() {
        return new RestoreDeclaration(CheckpointSequence.NONE, ABSENT, Set.of());
    }

    /**
     * Reads the list that an operator sent. A list that names nothing, an entry that is not a scope, too many entries
     * and a repeated entry are all refused, so that no list is silently corrected.
     *
     * @param requested {@code null} when the operator declared no list
     */
    public static List<String> scopesOf(List<String> requested) {
        if (requested == null) {
            return List.of();
        }
        if (requested.isEmpty() || requested.size() > MAX_SCOPES) {
            throw invalid("A scope list names 1 to " + MAX_SCOPES + " scopes, or is left out");
        }
        Set<String> seen = new HashSet<>();
        for (String scope : requested) {
            if (scope == null || !SCOPE.matcher(scope).matches()) {
                throw invalid("A scope is up to 80 letters, digits and . _ + -");
            }
            if (!seen.add(scope)) {
                throw invalid("The scope " + scope + " is listed more than once");
            }
        }
        return sorted(requested);
    }

    private static List<String> sorted(List<String> scopes) {
        return scopes.stream().sorted().toList();
    }

    private static Problem invalid(String why) {
        return Problem.invalid("INVALID_DECLARATION", why);
    }

    /** The restored services joined by {@code +}, or {@code -}. */
    public String restoredText() {
        return restored.isEmpty()
                ? ABSENT
                : restored.stream().map(Participant::code).sorted().collect(Collectors.joining("+"));
    }

    /** Whether the operator declared a scope list. */
    public boolean scopesDeclared() {
        return !scopes.isEmpty();
    }

    /** The declared scopes joined by a comma, which no scope contains. */
    public String scopesText() {
        return String.join(",", scopes);
    }

    public String coverage() {
        return scopesDeclared() ? DECLARED : UNDECLARED;
    }
}
