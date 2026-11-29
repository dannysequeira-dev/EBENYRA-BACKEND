package com.ebenyra.archfixtures.compliant.domain;

public record Counter(long value) {

    public Counter increment() {
        return new Counter(Math.addExact(value, 1));
    }
}
