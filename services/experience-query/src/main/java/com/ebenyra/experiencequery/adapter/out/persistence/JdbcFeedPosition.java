package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.infrastructure.messaging.ConsumerPositions;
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
    }
}
