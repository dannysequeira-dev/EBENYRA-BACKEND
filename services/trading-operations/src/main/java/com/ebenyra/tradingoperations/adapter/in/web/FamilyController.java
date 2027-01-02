package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.FamilyService;
import com.ebenyra.tradingoperations.domain.FamilyConfig;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The configuration of the alternate lines of a family. */
@RestController
@RequestMapping("/internal/v1/trading/derivative-families")
public class FamilyController {

    private final FamilyService families;

    public FamilyController(FamilyService families) {
        this.families = families;
    }

    public record FamilyRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            UUID marketId,
            Long expectedVersion,
            Boolean enabled,
            Integer above,
            Integer below,
            String increment,
            String minLine,
            String maxLine,
            UUID modelId,
            String reason) {}

    @GetMapping
    public FamilyConfig family(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam UUID marketId) {
        caller.require("trading:read");
        return families.current(caller.scope(tenantId, bookId), profileId, marketId);
    }

    @PostMapping
    public FamilyConfig family(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody FamilyRequest request) {
        // Stopping a family only protects; a family that prices puts on offer in its author's name.
        if (Boolean.FALSE.equals(request.enabled())) {
            Directions.requireProtect(caller);
        } else {
            caller.require("trading:instruct");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.expectedVersion() == null
                || request.enabled() == null
                || request.above() == null
                || request.below() == null) {
            throw Problem.invalid(
                    "INVALID_REQUEST", "The expected version, the state and both line counts are required");
        }
        return families.set(new FamilyService.Command(
                scope,
                caller.name(),
                request.profileId(),
                request.marketId(),
                request.expectedVersion(),
                request.enabled(),
                request.above(),
                request.below(),
                request.increment(),
                request.minLine(),
                request.maxLine(),
                request.modelId(),
                request.reason(),
                Directions.by(originator)));
    }
}
