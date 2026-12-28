package com.ebenyra.tradingoperations.domain;

import java.time.Instant;

/**
 * One state an instruction was given, in the order the states were recorded.
 *
 * @param instruction what was asked and calculated; its own state is the present one and not the one of this transition
 */
public record Transition(
        long sequence,
        Instruction.State state,
        String code,
        String actor,
        Instant recordedAt,
        Instruction instruction) {}
