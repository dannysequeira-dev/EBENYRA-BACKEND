package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.TakedownService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The whole book at once: what is still offered, and taking all of it off the board. */
@RestController
@RequestMapping("/internal/v1/board")
public class TakedownController {

    private final TakedownService takedown;

    public TakedownController(TakedownService takedown) {
        this.takedown = takedown;
    }

    /** @param idempotencyKey binds a delegated request; a repeat takes off what is on then */
    public record TakedownRequest(UUID tenantId, UUID bookId, UUID after, String idempotencyKey, String reason) {}

    @PostMapping("/takedown")
    public TakedownService.Result takeDown(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody TakedownRequest request) {
        Directions.requireWithdraw(caller);
        return takedown.takeDown(new TakedownService.Command(
                caller.scope(request.tenantId(), request.bookId()),
                request.after(),
                caller.name(),
                request.reason(),
                Directions.by(originator)));
    }

    @GetMapping("/live")
    public TakedownService.Live live(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam UUID tenantId, @RequestParam UUID bookId) {
        caller.require("board:read");
        return takedown.live(caller.scope(tenantId, bookId));
    }
}
