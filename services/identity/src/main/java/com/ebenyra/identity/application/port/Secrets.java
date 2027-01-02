package com.ebenyra.identity.application.port;

/** Random values of 256 bits, as URL-safe text. */
public interface Secrets {

    String next();
}
