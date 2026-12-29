package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.experiencequery.application.TickerReadService;
import com.ebenyra.infrastructure.platform.Caller;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TickerController {

    private static final int MAX_SESSIONS = 200;

    private final TickerReadService ticker;

    public TickerController(TickerReadService ticker) {
        this.ticker = ticker;
    }

    public record Read(UUID tenantId, UUID bookId, List<UUID> sessionIds, String cursor) {
        public Read {
            // Kept with any null entry, which the request check refuses.
            sessionIds = sessionIds == null
                    ? List.of()
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(sessionIds));
        }

        @Override
        public List<UUID> sessionIds() {
            return java.util.Collections.unmodifiableList(sessionIds);
        }
    }

    @GetMapping("/v1/staff/trading/ticker")
    public TickerReadService.Latest latest(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam UUID tenantId, @RequestParam UUID bookId) {
        caller.require("trading:ticker");
        return ticker.latest(caller.scope(tenantId, bookId));
    }

    @PostMapping("/internal/v1/realtime/ticker-reads")
    public TickerReadService.Page read(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Read read) {
        caller.require("ticker:read");
        if (read.sessionIds().isEmpty()
                || read.sessionIds().size() > MAX_SESSIONS
                || read.sessionIds().contains(null)
                || read.cursor() == null
                || read.cursor().length() > 128) {
            throw Problem.invalid("INVALID_REQUEST", "A read names staff sessions and a cursor");
        }
        return ticker.read(caller.scope(read.tenantId(), read.bookId()), read.sessionIds(), read.cursor());
    }
}
