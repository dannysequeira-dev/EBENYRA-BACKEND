package com.ebenyra.websocketgateway.application;

import com.ebenyra.websocketgateway.domain.Message;

/** One connected client, as the live delivery writes to it. */
public interface Client {

    /** Why a connection is ended. */
    enum Closing {
        SESSION_ENDED,
        PROTOCOL_VIOLATION,
        TOO_MANY,
        IDLE
    }

    void send(Message message);

    void close(Closing why);
}
