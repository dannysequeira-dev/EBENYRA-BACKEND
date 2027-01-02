package com.ebenyra.marketpublication.domain;

/** Whether a book may publish, as its owner last stated it, ordered by security epoch and publication version. */
public record Fence(long epoch, long version, boolean open) {

    /**
     * @param fence what is held after the answer
     * @param confirms false for an answer that is older than what is held: it is ignored altogether
     * @param contradiction the same statement number came with another state
     */
    public record Judged(Fence fence, boolean confirms, boolean contradiction) {}

    /** Judges an answer against what is held, which is null for a book that was never stated. */
    public static Judged judge(Fence held, Fence answer) {
        if (held == null || answer.epoch > held.epoch || answer.epoch == held.epoch && answer.version > held.version) {
            return new Judged(answer, true, false);
        }
        if (answer.epoch < held.epoch || answer.version < held.version) {
            return new Judged(held, false, false);
        }
        if (answer.open == held.open) {
            return new Judged(held, true, false);
        }
        // Blocked wins.
        return new Judged(new Fence(held.epoch, held.version, false), true, true);
    }
}
