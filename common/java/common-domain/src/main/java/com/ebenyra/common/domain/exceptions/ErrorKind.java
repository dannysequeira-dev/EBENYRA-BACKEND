package com.ebenyra.common.domain.exceptions;

/** What went wrong, in terms that mean the same to every transport. */
public enum ErrorKind {
    INVALID,
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,
    UNAVAILABLE
}
