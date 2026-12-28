package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What following reads from the feed, pricing and publication owners. It changes nothing there. */
public interface FollowReads {

    record Proposal(
            String providerId,
            String streamId,
            String messageId,
            int marketRevision,
            boolean american,
            List<MarketChange.Odds> selections,
            Instant observedAt,
            Instant expiresAt,
            Instant receivedAt,
            String mainLine) {
        public Proposal {
            selections = List.copyOf(selections);
        }
    }

    /** The unexpired proposals of the feed owner for the market, without any behind a gap. */
    List<Proposal> proposals(Scope scope, UUID marketId);

    /** What moves the main line around an anchor market. */
    List<Proposal> lineProposals(Scope scope, UUID anchorMarketId);

    /** The current price version, 0 when the market was never priced for the profile. */
    long priceVersion(Scope scope, UUID profileId, UUID marketId);

    long boardRevision(Scope scope, UUID eventId);

    /** Whether the publication owner offers the market of the profile now. */
    boolean offered(Scope scope, UUID profileId, UUID marketId);
}
