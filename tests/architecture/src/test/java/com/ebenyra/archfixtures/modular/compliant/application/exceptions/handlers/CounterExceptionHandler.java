package com.ebenyra.archfixtures.modular.compliant.application.exceptions.handlers;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps a refusal of a counter to the answer of the transport. */
@RestControllerAdvice
public final class CounterExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public String refuse(IllegalArgumentException refusal) {
        return "The counter was refused";
    }
}
