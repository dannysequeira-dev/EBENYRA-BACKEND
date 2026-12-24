package com.ebenyra.marketcatalog.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.DateTimeException;
import java.util.function.Function;

/** A parameter that is present but blank or malformed is refused: it never widens what is returned. */
final class RequestParameters {

    private RequestParameters() {}

    static <T> T stated(String value, Function<String, T> parse) {
        if (value == null) {
            return null;
        }
        try {
            return parse.apply(value);
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "A parameter is blank or malformed");
        }
    }
}
