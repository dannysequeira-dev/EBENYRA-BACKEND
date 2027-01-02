package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;

/** The refusals of S02. A sign-in or a session states no reason: the audit has it. */
final class Refusals {

    private Refusals() {}

    static Problem signIn() {
        return new Problem(ErrorKind.FORBIDDEN, "SIGN_IN_REFUSED", "Sign-in was refused", false);
    }

    static Problem session() {
        return new Problem(ErrorKind.FORBIDDEN, "SESSION_INVALID", "The session is not valid", false);
    }

    /** A session that may only enrol a second factor, or that is below what the book now asks. It is still valid. */
    static Problem enrolment() {
        return new Problem(ErrorKind.FORBIDDEN, "ENROLMENT_REQUIRED", "Enrol a second factor first", false);
    }

    /** The policy of the book cannot be told now; the session is not judged and stays. */
    static Problem policyUnresolved() {
        return new Problem(
                ErrorKind.UNAVAILABLE, "POLICY_UNRESOLVED", "The rules of this book cannot be confirmed", true);
    }

    /** The refusal for why a session opens nothing now, by the name of {@link Authorization}. */
    static Problem ended(String why) {
        return switch (why) {
            case "SESSION_RESTRICTED" -> enrolment();
            case "POLICY_UNRESOLVED" -> policyUnresolved();
            default -> session();
        };
    }

    static Problem notAllowed() {
        return new Problem(ErrorKind.FORBIDDEN, "NOT_ALLOWED", "This is not allowed here", false);
    }

    static Problem token() {
        return Problem.conflict("TOKEN_INVALID", "The link is not valid any more");
    }

    static Problem again() {
        return new Problem(ErrorKind.FORBIDDEN, "SIGN_IN_AGAIN", "Start the sign-in again", false);
    }

    static Problem stepUp() {
        return new Problem(ErrorKind.FORBIDDEN, "STEP_UP_REQUIRED", "Authenticate again for this", false);
    }

    static Problem code() {
        return new Problem(ErrorKind.FORBIDDEN, "CODE_REFUSED", "The code was refused", false);
    }

    static Problem tryLater() {
        return new Problem(ErrorKind.UNAVAILABLE, "TRY_LATER", "Too many attempts; try again later", true);
    }

    static Problem closed() {
        return new Problem(ErrorKind.UNAVAILABLE, "CLOSED_MODE", "The service is closed for recovery", false);
    }

    static Problem importPending() {
        return new Problem(
                ErrorKind.UNAVAILABLE, "IMPORT_PENDING", "The service waits for the import after its restore", true);
    }

    static Problem authority() {
        return new Problem(
                ErrorKind.UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "The organization cannot be confirmed", true);
    }
}
