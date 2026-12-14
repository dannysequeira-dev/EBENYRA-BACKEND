package com.ebenyra.common.application.ports;

import com.ebenyra.common.domain.exceptions.Problem;

/** An authenticated principal as a use case sees it. How it authenticated is not its concern. */
public interface Actor {

    String name();

    boolean has(String permission);

    default void require(String permission) {
        if (!has(permission)) {
            throw Problem.forbidden();
        }
    }
}
