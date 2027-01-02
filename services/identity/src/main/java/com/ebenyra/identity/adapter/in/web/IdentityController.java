package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.Call;
import com.ebenyra.identity.application.Containment;
import com.ebenyra.identity.application.EpochGate;
import com.ebenyra.identity.application.FederatedSignIn;
import com.ebenyra.identity.application.Onboarding;
import com.ebenyra.identity.application.Openings;
import com.ebenyra.identity.application.SessionService;
import com.ebenyra.identity.application.SignIn;
import com.ebenyra.identity.application.SignInMethods;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The calls that the edge makes for a person. Handles, tokens and passwords travel in bodies, never in a path or a query
 * string. The host is the verified host of the edge; no host means the staff host.
 */
@RestController
@RequestMapping("/internal/v1/identity")
public class IdentityController {

    public record NameRequest(String host, String email, String source) {}

    public record Redemption(String host, String token, String password, Boolean acceptTerms, String source) {}

    public record Credentials(
            String host, String email, String password, String deviceToken, String previousHandle, String source) {}

    public record Presented(String handle, String host, Boolean activity, UUID sessionId, String source) {}

    public record PasswordChange(
            String handle, String host, String currentPassword, String newPassword, String source) {}

    public record FactorStep(
            String host,
            String challenge,
            String code,
            String recoveryCode,
            String deviceToken,
            String previousHandle,
            String source) {}

    public record StepUp(String handle, String host, String password, String code, String source) {}

    public record FactorRequest(String handle, String host, String code, String source) {}

    public record MethodRequest(String handle, String host, UUID identityId, String source) {}

    public record FederatedStart(String host, String purpose, String handle, String source) {}

    public record Callback(
            String host,
            String state,
            String code,
            String browserToken,
            String deviceToken,
            String previousHandle,
            String source) {}

    public record Terms(String host, String token, Boolean acceptTerms, String source) {}

    public record Containing(UUID subjectId, String action, String source) {}

    private static final Map<String, String> ACCEPTED = Map.of("status", "ACCEPTED");

    private final Onboarding onboarding;
    private final SignIn signIn;
    private final SessionService sessions;
    private final EpochGate epochs;

    private final SignInMethods methods;
    private final FederatedSignIn federated;
    private final Containment containment;
    private final Pace pace;

    public IdentityController(
            Onboarding onboarding,
            SignIn signIn,
            SessionService sessions,
            EpochGate epochs,
            SignInMethods methods,
            FederatedSignIn federated,
            Containment containment,
            Pace pace) {
        this.methods = methods;
        this.federated = federated;
        this.containment = containment;
        this.pace = pace;
        this.onboarding = onboarding;
        this.signIn = signIn;
        this.sessions = sessions;
        this.epochs = epochs;
    }

    @PostMapping("/registrations")
    public ResponseEntity<Map<String, String>> register(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody NameRequest request) {
        Call call = call(caller, request.source());
        pace.hold(() -> {
            onboarding.register(call, request.host(), request.email());
            return ACCEPTED;
        });
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ACCEPTED);
    }

    @PostMapping("/verifications")
    public Map<String, String> verify(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Redemption request) {
        Call call = call(caller, request.source());
        return pace.hold(() -> {
            onboarding.verify(
                    call,
                    request.host(),
                    request.token(),
                    request.password(),
                    Boolean.TRUE.equals(request.acceptTerms()));
            return Map.of("status", "ACTIVE");
        });
    }

    @PostMapping("/recoveries")
    public ResponseEntity<Map<String, String>> recover(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody NameRequest request) {
        Call call = call(caller, request.source());
        pace.hold(() -> {
            onboarding.requestRecovery(call, request.host(), request.email());
            return ACCEPTED;
        });
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ACCEPTED);
    }

    @PostMapping("/recoveries/completions")
    public Map<String, String> completeRecovery(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Redemption request) {
        Call call = call(caller, request.source());
        return pace.hold(() -> {
            onboarding.completeRecovery(call, request.host(), request.token(), request.password());
            return Map.of("status", "RECOVERED");
        });
    }

    @PostMapping("/sessions")
    public Openings.SignedIn signIn(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Credentials request) {
        Call call = call(caller, request.source());
        return pace.hold(() -> signIn.signIn(
                call,
                request.host(),
                request.email(),
                request.password(),
                request.deviceToken(),
                request.previousHandle()));
    }

    @PostMapping("/sessions/factor")
    public Openings.SignedIn factor(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody FactorStep request) {
        Call call = call(caller, request.source());
        return pace.hold(() -> signIn.completeFactor(
                call,
                request.host(),
                request.challenge(),
                request.code(),
                request.recoveryCode(),
                request.deviceToken(),
                request.previousHandle()));
    }

    @PostMapping("/sessions/step-up")
    public SignIn.Changed stepUp(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody StepUp request) {
        Call call = call(caller, request.source());
        return pace.hold(
                () -> signIn.stepUp(call, request.handle(), request.host(), request.password(), request.code()));
    }

    @PostMapping("/methods")
    public SignInMethods.Listing methods(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody MethodRequest request) {
        require(caller);
        return methods.list(request.handle(), request.host());
    }

    @PostMapping("/factors/totp")
    public SignInMethods.Enrolment enrol(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody FactorRequest request) {
        require(caller);
        return methods.enrol(request.handle(), request.host());
    }

    @PostMapping("/factors/totp/confirmation")
    public SignInMethods.Confirmed confirm(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody FactorRequest request) {
        return methods.confirm(call(caller, request.source()), request.handle(), request.host(), request.code());
    }

    @PostMapping("/factors/totp/removal")
    public Map<String, String> dropFactor(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody FactorRequest request) {
        methods.dropFactor(call(caller, request.source()), request.handle(), request.host(), request.code());
        return Map.of("status", "REMOVED");
    }

    @PostMapping("/methods/unlink")
    public Map<String, String> unlink(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody MethodRequest request) {
        methods.unlink(call(caller, request.source()), request.handle(), request.host(), request.identityId());
        return Map.of("status", "REMOVED");
    }

    @PostMapping("/methods/password/removal")
    public Map<String, String> dropPassword(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody MethodRequest request) {
        methods.dropPassword(call(caller, request.source()), request.handle(), request.host());
        return Map.of("status", "REMOVED");
    }

    @PostMapping("/federated/start")
    public FederatedSignIn.Started start(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody FederatedStart request) {
        return federated.start(call(caller, request.source()), request.host(), request.purpose(), request.handle());
    }

    @PostMapping("/federated/complete")
    public Openings.SignedIn complete(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Callback request) {
        return federated.complete(
                call(caller, request.source()),
                request.host(),
                request.state(),
                request.code(),
                request.browserToken(),
                request.deviceToken(),
                request.previousHandle());
    }

    @PostMapping("/federated/registrations")
    public Openings.SignedIn acceptTerms(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Terms request) {
        return federated.acceptTerms(
                call(caller, request.source()),
                request.host(),
                request.token(),
                Boolean.TRUE.equals(request.acceptTerms()));
    }

    /** A permission of its own, which no deployed caller holds before the grants of C3. */
    @PostMapping("/subjects/containment")
    public Map<String, String> contain(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Containing request) {
        if (!caller.has("identity:containment")) {
            throw Problem.forbidden();
        }
        containment.contain(
                new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), request.source()),
                request.subjectId(),
                request.action());
        return Map.of("status", "DONE");
    }

    @PostMapping("/sessions/current")
    public SessionService.View current(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Presented request) {
        require(caller);
        return sessions.current(request.handle(), request.host(), Boolean.TRUE.equals(request.activity()));
    }

    @PostMapping("/sessions/list")
    public List<SessionService.Entry> list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Presented request) {
        require(caller);
        return sessions.list(request.handle(), request.host());
    }

    @PostMapping("/sessions/end")
    public Map<String, Integer> end(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Presented request) {
        return Map.of(
                "ended",
                sessions.end(call(caller, request.source()), request.handle(), request.host(), request.sessionId()));
    }

    @PostMapping("/sessions/sign-out")
    public Map<String, Integer> signOut(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Presented request) {
        return Map.of("ended", sessions.signOut(call(caller, request.source()), request.handle(), request.host()));
    }

    @PostMapping("/sessions/sign-out-all")
    public Map<String, Integer> signOutAll(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Presented request) {
        return Map.of(
                "ended", sessions.signOutEverywhere(call(caller, request.source()), request.handle(), request.host()));
    }

    @PostMapping("/password")
    public SignIn.Changed changePassword(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasswordChange request) {
        Call call = call(caller, request.source());
        return pace.hold(() -> signIn.changePassword(
                call, request.handle(), request.host(), request.currentPassword(), request.newPassword()));
    }

    @GetMapping("/status")
    public EpochGate.Status status(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        require(caller);
        return epochs.status();
    }

    private static void require(Caller caller) {
        if (!caller.has("identity:edge")) {
            throw Problem.forbidden();
        }
    }

    private static Call call(Caller caller, String source) {
        require(caller);
        return new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), source);
    }
}
