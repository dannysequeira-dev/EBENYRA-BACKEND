package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.SnapshotService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal snapshot of the boards of a book, for a consumer that builds or repairs its view. */
@RestController
public class SnapshotController {

    private final SnapshotService snapshots;

    public SnapshotController(SnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    @GetMapping("/internal/v1/board/snapshot")
    public SnapshotService.Page page(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "20") int limit) {
        caller.require("board:read");
        return snapshots.page(caller.scope(tenantId, bookId), after, limit);
    }
}
