package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.LineProfileService;
import com.ebenyra.tradingoperations.domain.LineProfile;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/trading/line-profiles")
public class LineProfileController {

    private final LineProfileService profiles;

    public LineProfileController(LineProfileService profiles) {
        this.profiles = profiles;
    }

    public record ProfileRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            LineProfile.Kind kind,
            String name,
            Boolean active,
            Long expectedVersion,
            String reason) {}

    @GetMapping
    public LineProfileService.Profiles profiles(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam UUID tenantId, @RequestParam UUID bookId) {
        caller.require("trading:read");
        return profiles.list(caller.scope(tenantId, bookId));
    }

    @PostMapping
    public LineProfile profile(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody ProfileRequest request) {
        if (!caller.has("trading:configure")) {
            caller.require("trading:instruct");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.expectedVersion() == null || request.active() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The expected version and the state are required");
        }
        return profiles.set(new LineProfileService.Command(
                scope,
                caller.name(),
                request.profileId(),
                request.kind(),
                request.name(),
                request.active(),
                request.expectedVersion(),
                request.reason(),
                Directions.by(originator)));
    }
}
