package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What an incident restores: some databases from one registered checkpoint, or nothing at all, and the scopes (a
 * {@code tenant.book} each) that the recovery runs must cover.
 *
 * <p>The scopes that must be covered are the union of two lists. The expected scopes come from a backup manifest of the
 * third format (ADR-022, option 2): those of the declared checkpoint, and as a floor those of the newest registered
 * checkpoint that states any. The declared scopes are what the operator adds. A declaration can only add: nothing the
 * operator lists removes an expected scope. Both lists are signed into the evidence digest, so both authorities attest
 * to them, and eligibility requires a counting newest run for every scope in the union.
 *
 * @param checkpoint {@link CheckpointSequence#NONE} when nothing is restored
 * @param checkpointDigest the manifest digest of the checkpoint, or {@code -}
 * @param scopes the declared scopes in code unit order without duplicates; empty when none was declared, which is not
 *     the same as a list that names nothing
 * @param basis where the expected scopes come from
 * @param expectedScopes the scopes that the manifests state, in code unit order without duplicates; empty when the
 *     basis is {@link ScopeBasis#NONE}, and then not the same as a manifest that states none
 */
public record RestoreDeclaration(
        CheckpointSequence checkpoint,
        String checkpointDigest,
        Set<Participant> restored,
        List<String> scopes,
        ScopeBasis basis,
        List<String> expectedScopes) {

    /**
     * Which manifest states the expected scopes.
     *
     * <ul>
     *   <li>{@code MANIFEST}: the declared checkpoint is an {@code ebenyra-backup/3} set.
     *   <li>{@code FLOOR}: it is not (an {@code ebenyra-backup/2} set, or nothing is restored), but another registered
     *       set is of the third format, and its scopes are the least that must be covered.
     *   <li>{@code NONE}: no registered set states scopes at all.
     * </ul>
     */
    public enum ScopeBasis {
        MANIFEST,
        FLOOR,
        NONE
    }

    /** What the incident view and the evidence document say about how the scopes were established. */
    public enum Coverage {
        VERIFIED_FROM_MANIFEST,
        DECLARED_ONLY,
        UNKNOWN_LEGACY
    }

    /** What stands where there is no value. */
    public static final String ABSENT = "-";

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
        expectedScopes = List.copyOf(expectedScopes);
        if (basis == null || (basis == ScopeBasis.NONE && !expectedScopes.isEmpty())) {
            throw new IllegalArgumentException("Expected scopes need a manifest that states them");
        }
        if (!expectedScopes.equals(sorted(expectedScopes))
                || new HashSet<>(expectedScopes).size() != expectedScopes.size()) {
            throw new IllegalArgumentException("Expected scopes are sorted and without duplicates");
        }
        if (basis == ScopeBasis.MANIFEST && restored.isEmpty()) {
            throw new IllegalArgumentException("Only a restored checkpoint is a manifest basis");
        }
        if (!scopes.isEmpty() && restored.isEmpty()) {
            throw new IllegalArgumentException("Scopes are declared only together with a restore");
        }
        if (!scopes.equals(sorted(scopes)) || new HashSet<>(scopes).size() != scopes.size()) {
            throw new IllegalArgumentException("Declared scopes are sorted and without duplicates");
        }
    }

    /** Without a manifest that states scopes. */
    public RestoreDeclaration(
            CheckpointSequence checkpoint, String checkpointDigest, Set<Participant> restored, List<String> scopes) {
        this(checkpoint, checkpointDigest, restored, scopes, ScopeBasis.NONE, List.of());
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

    /** The services whose databases state scopes (ADR-022): a restore must replace every one of them to be verified. */
    public static final Set<Participant> SCOPE_SOURCES =
            EnumSet.of(Participant.LEDGER, Participant.WALLET, Participant.TRANSACTIONS);

    /**
     * How the scopes were established. {@code VERIFIED_FROM_MANIFEST} needs both a manifest of the third format for the
     * declared checkpoint and a restore of every service that states scopes: the manifest says which scopes the set
     * held, and that is what the restored state holds only when nothing that states scopes survived. A service that was
     * not restored keeps whatever scopes it holds now, including those that the set never held, and no manifest says
     * which. Then the coverage is only what the operator declared, or unknown, whatever the manifest states: the
     * expected scopes are still required, but they are not the whole.
     */
    public Coverage coverage() {
        if (basis == ScopeBasis.MANIFEST && restored.containsAll(SCOPE_SOURCES)) {
            return Coverage.VERIFIED_FROM_MANIFEST;
        }
        return scopesDeclared() ? Coverage.DECLARED_ONLY : Coverage.UNKNOWN_LEGACY;
    }

    /** Whether any manifest of the third format states scopes for this restore. */
    public boolean hasExpectedScopes() {
        return basis != ScopeBasis.NONE;
    }

    /** The expected scopes joined by a comma, which no scope contains. */
    public String expectedScopesText() {
        return String.join(",", expectedScopes);
    }

    /** Whether any scope is required: a manifest states some, or the operator declared some. */
    public boolean restrictsScopes() {
        return hasExpectedScopes() || scopesDeclared();
    }

    /** The scopes that the recovery runs must cover: the expected and the declared ones. A declaration only adds. */
    public java.util.SortedSet<String> requiredScopes() {
        java.util.TreeSet<String> required = new java.util.TreeSet<>(expectedScopes);
        required.addAll(scopes);
        return required;
    }
}
