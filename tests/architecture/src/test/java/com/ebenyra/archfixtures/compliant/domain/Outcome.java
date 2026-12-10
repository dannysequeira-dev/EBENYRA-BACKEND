package com.ebenyra.archfixtures.compliant.domain;

/** A closed result type. It has no member of its own and is not a placeholder. */
public sealed interface Outcome {

    record Applied(long value) implements Outcome {}

    record Refused(String reason) implements Outcome {}
}
