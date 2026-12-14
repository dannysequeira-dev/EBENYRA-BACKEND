package com.ebenyra.wallet.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.wallet.domain.service.ports.input.service.FreezeReleaseService;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal operational API for the governed release of a frozen wallet. */
@RestController
@RequestMapping("/internal/v1/wallets/{walletId}")
public class FreezeReleaseController {

    private final FreezeReleaseService releases;

    public FreezeReleaseController(FreezeReleaseService releases) {
        this.releases = releases;
    }

    public record ReleaseRequestBody(UUID tenantId, UUID bookId, String reason) {}

    public record ReleaseRequestCreated(UUID requestId) {}

    public record ReleaseApproval(UUID tenantId, UUID bookId, UUID requestId) {}

    @PostMapping("/unfreeze-requests")
    public ReleaseRequestCreated request(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody ReleaseRequestBody request) {
        return new ReleaseRequestCreated(releases.request(
                caller, caller.scope(request.tenantId(), request.bookId()), walletId, request.reason()));
    }

    @PostMapping("/unfreeze-approvals")
    public void approve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID walletId,
            @RequestBody ReleaseApproval request) {
        if (request.requestId() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A required identifier is missing");
        }
        releases.approve(caller, caller.scope(request.tenantId(), request.bookId()), walletId, request.requestId());
    }
}
