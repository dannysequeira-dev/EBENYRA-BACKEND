package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.Call;
import com.ebenyra.identity.application.Evaluations;
import com.ebenyra.identity.application.KeyPublication;
import com.ebenyra.identity.application.StandingAuthority;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The calls of workloads about authority: evaluation, standing authority, session checks and the public keys. */
@RestController
@RequestMapping("/internal/v1/identity")
public class AuthorizationController {

    public record SessionCheckRequest(List<StandingAuthority.Item> items) {
        public SessionCheckRequest {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    private final Evaluations evaluations;
    private final StandingAuthority authority;
    private final KeyPublication keys;

    public AuthorizationController(Evaluations evaluations, StandingAuthority authority, KeyPublication keys) {
        this.evaluations = evaluations;
        this.authority = authority;
        this.keys = keys;
    }

    @PostMapping("/evaluations")
    public Evaluations.Issued evaluate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Evaluations.Request request) {
        return evaluations.evaluate(call(caller, "identity:evaluate"), request);
    }

    @PostMapping("/standing-authority")
    public StandingAuthority.Answer standing(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody StandingAuthority.Question question) {
        return authority.ask(call(caller, "identity:standing-authority"), question);
    }

    @PostMapping("/session-checks")
    public Map<String, Object> sessionChecks(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody SessionCheckRequest request) {
        return Map.of("results", authority.check(call(caller, "identity:session-checks"), request.items()));
    }

    /** Public keys: any authenticated workload. */
    @GetMapping("/jwks")
    public KeyPublication.KeySet jwks(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        return keys.read();
    }

    private static Call call(Caller caller, String permission) {
        if (!caller.has(permission)) {
            throw Problem.forbidden();
        }
        return new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), null);
    }
}
