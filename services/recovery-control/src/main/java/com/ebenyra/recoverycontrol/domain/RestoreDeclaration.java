package com.ebenyra.recoverycontrol.domain;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What an incident restores: some databases from one registered checkpoint, or nothing at all.
 *
 * @param checkpoint {@link CheckpointSequence#NONE} when nothing is restored
 * @param checkpointDigest the manifest digest of the checkpoint, or {@code -}
 */
public record RestoreDeclaration(CheckpointSequence checkpoint, String checkpointDigest, Set<Participant> restored) {

    /** What stands where there is no value. */
    public static final String ABSENT = "-";

    public RestoreDeclaration {
        // In the declaration order of the participants, so that the same set has one text.
        restored = Collections.unmodifiableSet(
                restored.isEmpty() ? EnumSet.noneOf(Participant.class) : EnumSet.copyOf(restored));
        if (checkpoint.equals(CheckpointSequence.NONE) != restored.isEmpty()
                || restored.isEmpty() != ABSENT.equals(checkpointDigest)) {
            throw new IllegalArgumentException("A restore names a checkpoint and its databases, or neither");
        }
    }

    public static RestoreDeclaration nothing() {
        return new RestoreDeclaration(CheckpointSequence.NONE, ABSENT, Set.of());
    }

    /** The restored services joined by {@code +}, or {@code -}. */
    public String restoredText() {
        return restored.isEmpty()
                ? ABSENT
                : restored.stream().map(Participant::code).sorted().collect(Collectors.joining("+"));
    }
}
