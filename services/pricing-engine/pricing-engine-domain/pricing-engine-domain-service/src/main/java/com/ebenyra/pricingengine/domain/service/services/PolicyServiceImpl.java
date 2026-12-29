package com.ebenyra.pricingengine.domain.service.services;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import com.ebenyra.pricingengine.domain.service.policies.PricingPermissions;
import com.ebenyra.pricingengine.domain.service.ports.dataaccess.PolicyRepository;
import com.ebenyra.pricingengine.domain.service.ports.input.service.PolicyService;
import com.ebenyra.pricingengine.domain.service.ports.output.message.PriceFacts;

public class PolicyServiceImpl implements PolicyService {

    private final PolicyRepository policies;
    private final PriceFacts facts;
    private final UnitOfWork transaction;

    public PolicyServiceImpl(PolicyRepository policies, PriceFacts facts, UnitOfWork transaction) {
        this.facts = facts;
        this.policies = policies;
        this.transaction = transaction;
    }

    @Override
    public PolicyView activate(Actor caller, Scope scope, long expectedVersion, PolicyView content, String reason) {
        caller.require(PricingPermissions.POLICY);
        if (reason == null
                || reason.isBlank()
                || reason.length() > 500
                || reason.chars().anyMatch(Character::isISOControl)) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        // Refused here when incoherent, so that no stored version is ever unusable.
        Policies.policy(content);
        Policies.ladder(content);
        Policies.requireScopeRules(content);
        PolicyView next = new PolicyView(
                expectedVersion + 1,
                content.margin(),
                content.minOverround(),
                content.maxOverround(),
                content.minFactor(),
                content.maxFactor(),
                content.maxMove(),
                content.maxReferenceOverround(),
                content.maxAgeSeconds(),
                content.ladderVersion(),
                content.rounding(),
                content.maxLine(),
                content.strategies(),
                content.markets(),
                content.maxCalibrationShift());
        return transaction.call(() -> {
            long inForce = policies.current(scope).map(PolicyView::version).orElse(0L);
            if (inForce != expectedVersion || !policies.append(scope, next, caller.name(), reason)) {
                throw Problem.conflict("VERSION_CONFLICT", "The policy has another version in force");
            }
            facts.policyChanged(scope, next.version());
            return next;
        });
    }

    @Override
    public PolicyView current(Actor caller, Scope scope) {
        caller.require(PricingPermissions.READ);
        return transaction.readOnly(() -> policies.current(scope).orElseThrow(Problem::notFound));
    }
}
