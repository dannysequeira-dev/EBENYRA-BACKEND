package com.ebenyra.experiencequery.adapter.in.scheduling;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.TickerService;
import com.ebenyra.experiencequery.config.ExperienceProperties;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** One read of the trading feed per projected book and cycle, whoever watches. */
@Component
public class TickerPoller {

    private static final Logger LOG = LoggerFactory.getLogger(TickerPoller.class);

    private final TickerService ticker;
    private final List<Scope> scopes;

    public TickerPoller(TickerService ticker, ExperienceProperties properties) {
        this.ticker = ticker;
        this.scopes = properties.trading() == null
                ? List.of()
                : properties.scopes().stream()
                        .map(scope -> scope.split("/", 2))
                        .map(parts -> new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1])))
                        .toList();
    }

    @Scheduled(fixedDelayString = "${ebenyra.experience.ticker-delay:1s}")
    public void read() {
        for (Scope scope : scopes) {
            try {
                ticker.read(scope);
            } catch (RuntimeException failed) {
                LOG.warn("Reading trading for book {} failed and is tried again", scope.bookId(), failed);
            }
        }
    }
}
