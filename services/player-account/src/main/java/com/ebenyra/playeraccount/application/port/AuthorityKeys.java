package com.ebenyra.playeraccount.application.port;

/** The two offline authority keys of the image. */
public interface AuthorityKeys {

    boolean signed(String statement, String first, String second);
}
