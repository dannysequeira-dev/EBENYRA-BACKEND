package com.ebenyra.tradingoperations.application;

import com.ebenyra.tradingoperations.domain.Instruction;
import java.time.Duration;
import java.time.Instant;

/**
 * The publication owner refused because the book may not publish (F012-02). Automatic work does not count it as an
 * attempt and does not use up what it was made from; it asks again later, at growing distances, so that a blocked book
 * is not asked at every pass.
 */
final class BookBlocked {

    static final String CODE = "BOOK_BLOCKED";

    private static final Duration FIRST = Duration.ofSeconds(30);
    private static final Duration LONGEST = Duration.ofMinutes(5);

    private BookBlocked() {}

    static boolean ended(Instruction instruction) {
        return instruction.state() == Instruction.State.FAILED && CODE.equals(instruction.refusalCode());
    }

    /** Whether it ended for want of authority, which uses up neither an attempt nor what it was made from. */
    static boolean unauthorized(Instruction instruction) {
        return InstructionService.AUTHORITY_WAIT.equals(instruction.refusalCode())
                || FollowGuard.DENIED.equals(instruction.refusalCode());
    }

    /** Whether it is too early to ask again, after so many refusals in a row, the newest decided at {@code last}. */
    static boolean holds(int refusals, Instant last, Instant now) {
        if (refusals < 1) {
            return false;
        }
        Duration wait = FIRST.multipliedBy(1L << Math.min(refusals - 1, 10));
        return now.isBefore(last.plus(wait.compareTo(LONGEST) > 0 ? LONGEST : wait));
    }
}
