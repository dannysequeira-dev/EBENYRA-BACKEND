package com.ebenyra.marketcatalog.domain.service.ports.output.message;

import com.ebenyra.marketcatalog.domain.service.dto.message.MarketFact;

/** The outbox of the service, written in the transaction of the change. */
public interface MarketFacts {

    void record(MarketFact fact);
}
