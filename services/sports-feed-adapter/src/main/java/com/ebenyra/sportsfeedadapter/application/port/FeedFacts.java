package com.ebenyra.sportsfeedadapter.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
import com.ebenyra.sportsfeedadapter.domain.StreamState;

/** The facts of S08, written in the transaction of what they state. They carry no credential and no raw payload. */
public interface FeedFacts {

    void accepted(Scope scope, Receipt receipt);

    void degraded(Scope scope, String providerId, String streamId, StreamState state);

    void recovered(Scope scope, String providerId, String streamId, StreamState state);
}
