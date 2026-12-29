package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.experiencequery.application.RebuildService;
import com.ebenyra.infrastructure.platform.Caller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** The operator command that builds the view again. */
@RestController
public class RebuildController {

    private final RebuildService rebuilds;

    public RebuildController(RebuildService rebuilds) {
        this.rebuilds = rebuilds;
    }

    @PostMapping("/internal/v1/projection/rebuild")
    public RebuildService.Result rebuild(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        caller.require("experience:rebuild");
        // The rebuild closes the view of every book, so the caller has to cover every one of them.
        rebuilds.scopes().forEach(scope -> caller.scope(scope.tenantId(), scope.bookId()));
        return rebuilds.requested();
    }
}
