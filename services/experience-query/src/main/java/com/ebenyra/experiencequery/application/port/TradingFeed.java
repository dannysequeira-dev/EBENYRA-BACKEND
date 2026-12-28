package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.domain.FeedTransition;
import java.time.Instant;
import java.util.List;

/** The states of the instructions of a book, as the trading owner gives them. */
public interface TradingFeed {

    int PAGE = 200;

    /** States recorded at or after {@code since} and after the sequence, in sequence order. */
    List<FeedTransition> transitions(Scope scope, Instant since, long after);
}
