package com.ebenyra.recoverycontrol.domain;

/** One control log entry: its number and the digest that chains it to those before it. */
public record LogPosition(long sequence, String digest) {

    public String text() {
        return sequence + ":" + digest;
    }
}
