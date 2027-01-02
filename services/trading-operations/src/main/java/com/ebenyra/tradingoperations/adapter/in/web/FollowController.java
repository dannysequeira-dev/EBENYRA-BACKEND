package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.application.FollowRuleService;
import com.ebenyra.tradingoperations.application.LockService;
import com.ebenyra.tradingoperations.application.TakeoverService;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Lock;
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

/** Locks and follow rules. */
@RestController
@RequestMapping("/internal/v1/trading")
public class FollowController {

    private final LockService locks;
    private final FollowRuleService rules;
    private final TakeoverService takeovers;

    public FollowController(LockService locks, FollowRuleService rules, TakeoverService takeovers) {
        this.takeovers = takeovers;
        this.locks = locks;
        this.rules = rules;
    }

    public record LockRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            UUID marketId,
            Boolean locked,
            Long durationSeconds,
            Long expectedRevision,
            String reason) {}

    public record RuleRequest(
            UUID tenantId,
            UUID bookId,
            UUID profileId,
            UUID eventId,
            Long expectedVersion,
            Boolean active,
            FollowRule.Source source,
            List<FollowRule.Controlled> markets,
            Long policyVersion,
            Long durationSeconds,
            String reason) {
        public RuleRequest {
            markets = markets == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(markets));
        }

        @Override
        public List<FollowRule.Controlled> markets() {
            return Collections.unmodifiableList(markets);
        }
    }

    @GetMapping("/locks")
    public Lock lock(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam UUID marketId) {
        caller.require("trading:read");
        return locks.current(caller.scope(tenantId, bookId), profileId, marketId);
    }

    @PostMapping("/locks")
    public LockService.Changed lock(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody LockRequest request) {
        if (Boolean.TRUE.equals(request.locked())) {
            Directions.requireProtect(caller);
        } else {
            caller.require("trading:instruct");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.locked() == null || request.expectedRevision() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The state and the expected revision are required");
        }
        return locks.change(new LockService.Command(
                scope,
                caller.name(),
                request.profileId(),
                request.marketId(),
                request.locked(),
                request.durationSeconds(),
                request.expectedRevision(),
                request.reason(),
                Directions.by(originator)));
    }

    @GetMapping("/follow-rules")
    public FollowRuleService.View rule(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID profileId,
            @RequestParam UUID eventId) {
        caller.require("trading:read");
        return rules.current(caller.scope(tenantId, bookId), profileId, eventId);
    }

    /** A rule puts prices on offer on its author's behalf, so it takes both grants, and both books when it follows one. */
    @PostMapping("/follow-rules")
    public FollowRule follow(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = Originator.ATTRIBUTE, required = false) Originator originator,
            @RequestBody RuleRequest request) {
        // Stopping a rule only protects.
        if (Boolean.FALSE.equals(request.active())) {
            Directions.requireProtect(caller);
        } else {
            caller.require("trading:instruct");
            caller.require("trading:publish");
        }
        Scope scope = caller.scope(request.tenantId(), request.bookId());
        if (request.active() == null || request.expectedVersion() == null) {
            throw Problem.invalid("INVALID_REQUEST", "The state and the expected version are required");
        }
        if (request.markets().stream().anyMatch(java.util.Objects::isNull)) {
            throw Problem.invalid("INVALID_REQUEST", "A market is missing");
        }
        var source = request.source();
        if (source != null && source.bookId() != null) {
            if (originator == null) {
                caller.scope(request.tenantId(), source.bookId());
            } else if (!source.bookId().equals(scope.bookId()) && !Boolean.FALSE.equals(request.active())) {
                takeovers.requireSourceBook(new Scope(scope.tenantId(), source.bookId()), Directions.by(originator));
            }
        }
        return rules.set(new FollowRuleService.Command(
                scope,
                caller.name(),
                request.profileId(),
                request.eventId(),
                request.expectedVersion(),
                request.active(),
                request.source(),
                request.markets(),
                request.policyVersion(),
                request.durationSeconds(),
                request.reason(),
                Directions.by(originator)));
    }
}
