package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.Bootstrap;
import com.ebenyra.identity.application.Call;
import com.ebenyra.identity.application.Confirmations;
import com.ebenyra.identity.application.FactFeed;
import com.ebenyra.identity.application.Openings;
import com.ebenyra.identity.application.Passkeys;
import com.ebenyra.identity.application.Restoration;
import com.ebenyra.identity.application.SignIn;
import com.ebenyra.identity.application.StaffInvitations;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Passkeys and invitations of staff, on the staff host, and the calls of the bootstrap and of readers of facts. */
@RestController
@RequestMapping("/internal/v1/identity")
public class StaffController {

    public record PasskeyRequest(
            String handle,
            String challenge,
            String credential,
            UUID passkeyId,
            String deviceToken,
            String previousHandle,
            String source) {}

    public record Acceptance(
            String handle, String token, String password, String code, String handoverCode, String source) {}

    public record Signed(String statement, String firstSignature, String secondSignature, String source) {}

    public record Confirmation(String handle, String host, String token, String source) {}

    private final Confirmations confirmations;
    private final Passkeys passkeys;
    private final StaffInvitations invitations;
    private final Bootstrap bootstrap;
    private final Restoration restoration;
    private final FactFeed facts;
    private final Pace pace;

    public StaffController(
            Passkeys passkeys,
            StaffInvitations invitations,
            Bootstrap bootstrap,
            Restoration restoration,
            Confirmations confirmations,
            FactFeed facts,
            Pace pace) {
        this.passkeys = passkeys;
        this.confirmations = confirmations;
        this.invitations = invitations;
        this.bootstrap = bootstrap;
        this.restoration = restoration;
        this.facts = facts;
        this.pace = pace;
    }

    @PostMapping("/factors/passkeys/options")
    public Passkeys.Challenge registrationOptions(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        require(caller, "identity:edge");
        return passkeys.registration(request.handle());
    }

    @PostMapping("/factors/passkeys")
    public Passkeys.Registration register(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        return passkeys.register(
                call(caller, request.source()), request.handle(), request.challenge(), request.credential());
    }

    @PostMapping("/factors/passkeys/removal")
    public Map<String, String> remove(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        passkeys.drop(call(caller, request.source()), request.handle(), request.passkeyId());
        return Map.of("status", "REMOVED");
    }

    @PostMapping("/sessions/passkey/options")
    public Passkeys.Challenge assertionOptions(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        return passkeys.assertion(call(caller, request.source()));
    }

    @PostMapping("/sessions/passkey")
    public Openings.SignedIn signIn(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        return passkeys.signIn(
                call(caller, request.source()),
                request.challenge(),
                request.credential(),
                request.deviceToken(),
                request.previousHandle());
    }

    @PostMapping("/sessions/step-up/passkey")
    public SignIn.Changed stepUp(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody PasskeyRequest request) {
        return passkeys.stepUp(
                call(caller, request.source()), request.handle(), request.challenge(), request.credential());
    }

    @PostMapping("/invitations/preparation")
    public StaffInvitations.Prepared prepare(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Acceptance request) {
        return invitations.prepare(call(caller, request.source()), request.token(), request.handoverCode());
    }

    @PostMapping("/invitations/acceptance")
    public StaffInvitations.Accepted accept(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Acceptance request) {
        Call call = call(caller, request.source());
        return pace.hold(() ->
                invitations.accept(call, request.token(), request.password(), request.code(), request.handoverCode()));
    }

    @PostMapping("/invitations/acceptance/signed-in")
    public Map<String, String> acceptSignedIn(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Acceptance request) {
        invitations.acceptSignedIn(call(caller, request.source()), request.handle(), request.token());
        return Map.of("status", "ACCEPTED");
    }

    /** Also for players: a mail link as authentication again. */
    @PostMapping("/sessions/confirmation")
    public Map<String, String> confirmation(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Confirmation request) {
        confirmations.request(call(caller, request.source()), request.handle(), request.host());
        return Map.of("status", "SENT");
    }

    @PostMapping("/sessions/confirmation/completion")
    public SignIn.Changed confirm(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Confirmation request) {
        return confirmations.complete(
                call(caller, request.source()), request.handle(), request.host(), request.token());
    }

    /** A permission of its own; the authority is in the two signatures. */
    @PostMapping("/bootstrap")
    public Map<String, Integer> bootstrap(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Signed request) {
        require(caller, "identity:bootstrap");
        return Map.of(
                "invited",
                bootstrap.apply(
                        new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), request.source()),
                        request.statement(),
                        request.firstSignature(),
                        request.secondSignature()));
    }

    /** Imports although the copy of S01 falls short (ADR-032): a statement of both authority keys, used once. */
    @PostMapping("/import-override")
    public Map<String, Object> importOverride(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Signed request) {
        require(caller, "identity:bootstrap");
        restoration.override(
                new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), request.source()),
                request.statement(),
                request.firstSignature(),
                request.secondSignature());
        return Map.of("imported", true);
    }

    @GetMapping("/facts")
    public FactFeed.Page facts(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(required = false) Long epoch,
            @RequestParam(defaultValue = "0") long after) {
        require(caller, "identity:facts");
        return facts.read(epoch, after);
    }

    private static void require(Caller caller, String permission) {
        if (!caller.has(permission)) {
            throw Problem.forbidden();
        }
    }

    private static Call call(Caller caller, String source) {
        require(caller, "identity:edge");
        return new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), source);
    }
}
