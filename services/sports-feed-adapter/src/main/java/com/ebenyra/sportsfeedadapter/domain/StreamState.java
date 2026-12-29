package com.ebenyra.sportsfeedadapter.domain;

/**
 * Where a stream of one provider stands in one book. The next sequence is accepted; a later or a refused one leaves a
 * gap that lasts until every message up to it, or a full snapshot at or after it, was accepted. Nothing goes back.
 *
 * @param lastSequence 0 before the first message
 * @param gapThrough the highest sequence known to exist
 * @param revision counts the changes of health, so that each one is a fact of its own
 */
public record StreamState(long lastSequence, String cursor, long gapThrough, long revision) {

    public enum Step {
        ACCEPT,
        STALE,
        GAP
    }

    /** The furthest a single message can push the gap, so that one wrong number cannot block a stream for good. */
    private static final long MAX_JUMP = 10_000;

    public static StreamState initial() {
        return new StreamState(0, null, 0, 0);
    }

    public boolean gap() {
        return gapThrough > lastSequence;
    }

    public Step step(long sequence) {
        if (sequence <= lastSequence) {
            return Step.STALE;
        }
        return lastSequence > 0 && sequence > lastSequence + 1 ? Step.GAP : Step.ACCEPT;
    }

    /** A sequence that exists and was not accepted. */
    public StreamState missing(long sequence) {
        long through = lastSequence > 0 ? Math.min(sequence, lastSequence + MAX_JUMP) : sequence;
        if (through <= lastSequence || through <= gapThrough) {
            return this;
        }
        return new StreamState(lastSequence, cursor, through, gap() ? revision : revision + 1);
    }

    public StreamState accepted(long sequence, String resume) {
        boolean healed = gap() && sequence >= gapThrough;
        return new StreamState(sequence, resume, gapThrough, healed ? revision + 1 : revision);
    }
}
