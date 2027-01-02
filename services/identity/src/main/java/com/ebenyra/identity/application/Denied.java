package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;

/** A refused command: it rolls its transaction back, and the reason is audited afterwards. */
final class Denied extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String reason;
    private final transient Problem problem;

    Denied(String reason, Problem problem) {
        super(reason);
        this.reason = reason;
        this.problem = problem;
    }

    static Denied forbidden(String reason) {
        return new Denied(reason, Problem.forbidden());
    }

    static Denied unseen(String reason) {
        return new Denied(reason, Problem.notFound());
    }

    static Denied conflict(String reason) {
        return new Denied(reason, Problem.conflict(reason, "The change is not possible as things are"));
    }

    static Denied invalid(String reason) {
        return new Denied(reason, Problem.invalid(reason, "The request is not valid"));
    }

    String reason() {
        return reason;
    }

    Problem problem() {
        return problem;
    }
}
