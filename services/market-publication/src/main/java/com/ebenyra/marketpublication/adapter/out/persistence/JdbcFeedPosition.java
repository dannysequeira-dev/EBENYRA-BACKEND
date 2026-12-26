package com.ebenyra.marketpublication.adapter.out.persistence;

import com.ebenyra.infrastructure.messaging.ConsumerPositions;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class JdbcFeedPosition implements FeedPosition {

    private final ConsumerPositions positions;

    public JdbcFeedPosition(JdbcClient jdbc) {
        this.positions = new ConsumerPositions(jdbc);
    }

    @Override
    public void forget() {
        positions.forget(CONSUMER);
        positions.forget(MARKETS);
        positions.forget(PRICES);
    }
}
