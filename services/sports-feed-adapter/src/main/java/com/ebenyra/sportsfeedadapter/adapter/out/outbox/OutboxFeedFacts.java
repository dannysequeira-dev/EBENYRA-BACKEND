package com.ebenyra.sportsfeedadapter.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.application.port.FeedFacts;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
import com.ebenyra.sportsfeedadapter.domain.StreamState;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Facts of the accepted proposals and of the health of a stream. Nothing relays them yet. */
@Component
public class OutboxFeedFacts implements FeedFacts {

    private final OutboxWriter outbox;

    public OutboxFeedFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void accepted(Scope scope, Receipt receipt) {
        outbox.append(
                scope,
                "OddsProposalAccepted",
                "OddsProposal",
                receipt.id(),
                1,
                Map.of(
                        "receiptId", receipt.id().toString(),
                        "providerId", receipt.proposal().providerId(),
                        "marketId", receipt.marketId().toString(),
                        "marketRevision", receipt.marketRevision(),
                        "sequence", receipt.proposal().sequence(),
                        "expiresAt", receipt.proposal().expiresAt().toString()));
    }

    @Override
    public void degraded(Scope scope, String providerId, String streamId, StreamState state) {
        health(scope, "FeedDegraded", providerId, streamId, state);
    }

    @Override
    public void recovered(Scope scope, String providerId, String streamId, StreamState state) {
        health(scope, "FeedRecovered", providerId, streamId, state);
    }

    private void health(Scope scope, String type, String providerId, String streamId, StreamState state) {
        UUID stream = DerivedId.of("feed-stream", scope.tenantId(), scope.bookId(), providerId, streamId);
        outbox.append(
                scope,
                type,
                "FeedStream",
                stream,
                state.revision(),
                Map.of("providerId", providerId, "streamId", streamId, "lastSequence", state.lastSequence()));
    }
}
