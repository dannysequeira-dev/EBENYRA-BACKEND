package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.TakeoverService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The standing work of a book and who is responsible for it. */
@RestController
@RequestMapping("/internal/v1/trading")
public class ResponsibilityController {

    private final TakeoverService takeovers;

    public ResponsibilityController(TakeoverService takeovers) {
        this.takeovers = takeovers;
    }

    public record TakeoverRequest(UUID tenantId, UUID bookId, String reason, List<TakeoverService.Item> items) {
        public TakeoverRequest {
            // An item may be null; each is judged on its own.
            items = items == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(items));
        }

        @Override
        public List<TakeoverService.Item> items() {
            return Collections.unmodifiableList(items);
        }
    }

    @GetMapping("/standing-work")
    public TakeoverService.Listing standing(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String responsible,
            @RequestParam(required = false) TakeoverService.State state) {
        caller.require("trading:read");
        return takeovers.standing(caller.scope(tenantId, bookId), responsible, state);
    }

    /** Nobody can do it for someone else: the person who calls becomes responsible. */
    @PostMapping("/responsibilities")
    public TakeoverService.Results takeOver(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody TakeoverRequest request) {
        caller.require("trading:instruct");
        caller.require("trading:publish");
        if (originator == null) {
            throw Problem.forbidden();
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return takeovers.claim(scope, Directions.by(originator), request.reason(), request.items());
    }
}
