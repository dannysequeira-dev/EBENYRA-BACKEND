package com.ebenyra.sportsfeedadapter.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.domain.FeedMapping;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
import com.ebenyra.sportsfeedadapter.domain.StreamState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface FeedStore {

    /** The stream, created when new and locked until the transaction ends. */
    StreamState lock(Scope scope, String providerId, String streamId);

    Optional<StreamState> stream(Scope scope, String providerId, String streamId);

    void save(Scope scope, String providerId, String streamId, StreamState state);

    Optional<Receipt> byMessage(Scope scope, String providerId, String streamId, String messageId);

    Optional<Receipt> byId(Scope scope, UUID receiptId);

    /**
     * The latest accepted proposal of each provider market that is mapped to this market, when it is not expired and its
     * stream has no gap.
     */
    List<Receipt> current(Scope scope, UUID marketId, boolean followsLine, Instant now, int limit);

    void insert(Scope scope, Receipt receipt, boolean followsLine);

    Optional<Instant> lastAccepted(Scope scope, String providerId, String streamId);

    /** The external markets mapped on a stream, as event and market identifiers joined by a space. */
    Set<String> mappedMarkets(Scope scope, String providerId, String streamId);

    /** Messages of a provider accepted since an instant, for its quota. */
    int acceptedSince(Scope scope, String providerId, Instant since);

    /** Records a refusal, up to a limit of records per provider and minute. */
    void refused(
            Scope scope, String providerId, String streamId, String messageId, String hash, String code, int limit);

    Optional<FeedMapping> mapping(
            Scope scope, String providerId, String streamId, String externalEventId, String externalMarketId);

    /** Appends the version; false when it exists already. */
    boolean insert(Scope scope, FeedMapping mapping, String actor, String reason);
}
