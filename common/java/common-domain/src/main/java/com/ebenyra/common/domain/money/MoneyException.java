package com.ebenyra.common.domain.money;

/** Rejection of a monetary value or operation. The code is stable and safe to expose. */
public class MoneyException extends IllegalArgumentException {

    private final String code;

    public MoneyException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
