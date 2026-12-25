package com.ebenyra.pricingengine.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PolicyService;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PricingService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal API of pricing. The tenant and book of a request are claims that the credential must cover. Permissions
 * are checked by the use cases.
 */
@RestController
@RequestMapping("/internal/v1")
public class PricingController {

    private final PricingService prices;
    private final PolicyService policies;

    public PricingController(PricingService prices, PolicyService policies) {
        this.prices = prices;
        this.policies = policies;
    }

    public record PolicyRequest(UUID tenantId, UUID bookId, Long expectedVersion, PolicyView policy, String reason) {}

    public record CalculationRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            String idempotencyKey,
            String reason,
            Long policyVersion,
            List<CalculatePrices.MarketRequest> markets) {
        public CalculationRequest {
            markets = markets == null ? List.of() : List.copyOf(markets);
        }
    }

    @PostMapping("/pricing-policies")
    public PolicyView activate(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PolicyRequest request) {
        if (request.policy() == null || request.expectedVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "policy and expectedVersion are required");
        }
        return policies.activate(
                caller,
                caller.scope(request.tenantId(), request.bookId()),
                request.expectedVersion(),
                request.policy(),
                request.reason());
    }

    @GetMapping("/pricing-policies")
    public PolicyView policy(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam UUID tenantId, @RequestParam UUID bookId) {
        return policies.current(caller, caller.scope(tenantId, bookId));
    }

    @PostMapping("/price-calculations")
    public Generation calculate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody CalculationRequest request) {
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        return prices.calculate(
                caller,
                scope,
                new CalculatePrices(
                        request.profileId(),
                        request.idempotencyKey(),
                        request.reason(),
                        request.policyVersion(),
                        request.markets()));
    }

    @GetMapping("/price-generations/{generationId}")
    public Generation generation(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID generationId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return prices.generation(caller, caller.scope(tenantId, bookId), generationId);
    }

    @GetMapping("/prices/{marketId}")
    public PriceBatch current(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId) {
        return prices.current(caller, caller.scope(tenantId, bookId), profileId, marketId);
    }

    @GetMapping("/prices/{marketId}/versions/{version}")
    public PriceBatch version(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @PathVariable long version,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId) {
        return prices.version(caller, caller.scope(tenantId, bookId), profileId, marketId, version);
    }

    @GetMapping("/prices/{marketId}/history")
    public List<PriceBatch> history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID marketId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "50") int limit) {
        return prices.history(caller, caller.scope(tenantId, bookId), profileId, marketId, after, limit);
    }
}
