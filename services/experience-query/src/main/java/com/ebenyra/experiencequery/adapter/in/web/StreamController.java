package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.StreamService;
import com.ebenyra.infrastructure.platform.Caller;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What changed in a book's view since a position, for the service that keeps live clients informed. */
@RestController
@RequestMapping("/internal/v1/stream")
public class StreamController {

    private final StreamService stream;

    /** @param resnapshot read the view again, then go on from {@code cursor} */
    public record Changes(boolean resnapshot, List<StreamService.Change> changes, String cursor, Instant asOf) {
        public Changes {
            changes = List.copyOf(changes);
        }
    }

    public StreamController(StreamService stream) {
        this.stream = stream;
    }

    @GetMapping
    public Changes changes(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam String cursor) {
        caller.require("stream:read");
        Scope scope = caller.scope(tenantId, bookId);
        var changes = stream.since(scope, StreamCursor.read(scope, cursor));
        return new Changes(
                changes.resnapshot(), changes.changes(), StreamCursor.write(scope, changes.next()), changes.asOf());
    }
}
