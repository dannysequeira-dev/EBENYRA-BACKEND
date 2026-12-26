package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.application.ReconciliationService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The operator command that releases blocked consumption by reconciling with the owner again. */
@RestController
public class ReconcileController {

    private final ReconciliationService reconciliation;

    public ReconcileController(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @PostMapping("/internal/v1/board/reconcile")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void reconcile(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        caller.require("board:write");
        // It can take boards down in every book that has one, so the caller has to cover each of them.
        reconciliation.affected().forEach(scope -> caller.scope(scope.tenantId(), scope.bookId()));
        reconciliation.release();
    }
}
