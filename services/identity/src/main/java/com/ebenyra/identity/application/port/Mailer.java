package com.ebenyra.identity.application.port;

/** Mail to a person. Sending happens after the commit and never delays or changes the answer. */
public interface Mailer {

    enum Kind {
        VERIFY,
        ALREADY_REGISTERED,
        RECOVER,
        PASSWORD_CHANGED,
        /** A sign-in method was added or removed. */
        METHOD_CHANGED,
        /** Somebody knows the password and guesses second factors. */
        SECOND_FACTOR_LIMIT,
        ACCOUNT_RESTRICTED,
        /** An invitation of staff. */
        INVITED,
        /** To the administrators of a tenant: authority of staff was restricted or a recovery touched it. */
        ADMINISTRATION_ALERT,
        /** A link that shows that the person of a session reads the address. */
        CONFIRM
    }

    /** @param token null for a notice */
    record Message(String recipient, Kind kind, String host, String token) {}

    /** Refuses when no mail service is configured. */
    void requireAvailable();

    void send(Message message);

    /** Sends now and tells whether the mail service took the message; never inside a transaction. */
    boolean deliver(Message message);
}
