package com.ebenyra.identity.application.port;

/** Common passwords, held locally: nothing about a password leaves the service. */
public interface Blocklist {

    boolean contains(String lowerCasePassword);
}
