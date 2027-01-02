package com.ebenyra.identity.application.port;

/** The key under which attempts of a name, a source or a realm are counted; it cannot be computed from a copy of them. */
public interface AttemptKeys {

    String of(String value);
}
