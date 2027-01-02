package com.ebenyra.playeraccount.adapter.in.web;

import static com.ebenyra.playeraccount.adapter.in.web.Requests.player;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.playerCommand;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.respond;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.playeraccount.application.SelfService;
import com.ebenyra.playeraccount.domain.Principal;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The own account of a player. No request names an account: it comes from the context. */
@RestController
@RequestMapping("/internal/v1/player-accounts/me")
public class PlayerController {

    public record Join(String idempotencyKey, Boolean acceptTerms, String termsVersion) {}

    public record Preferences(String idempotencyKey, Map<String, String> preferences) {
        public Preferences {
            preferences = preferences == null ? null : Map.copyOf(preferences);
        }
    }

    public record Protect(String idempotencyKey) {}

    public record Closure(String idempotencyKey, String reasonCode) {}

    private final SelfService self;

    public PlayerController(SelfService self) {
        this.self = self;
    }

    @GetMapping
    public Map<String, Object> me(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return self.me(actor);
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> join(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Join request) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(self.join(
                playerCommand(actor, request.idempotencyKey()),
                Boolean.TRUE.equals(request.acceptTerms()),
                request.termsVersion()));
    }

    @GetMapping("/preferences")
    public Map<String, String> preferences(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return self.preferences(actor);
    }

    @PostMapping("/preferences")
    public ResponseEntity<Map<String, String>> preference(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Preferences request) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(self.preference(playerCommand(actor, request.idempotencyKey()), request.preferences()));
    }

    @PostMapping("/protection")
    public ResponseEntity<Map<String, String>> protect(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Protect request) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(self.protect(playerCommand(actor, request.idempotencyKey())));
    }

    @PostMapping("/closure")
    public ResponseEntity<Map<String, String>> close(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Closure request) {
        Principal actor = player(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(self.close(playerCommand(actor, request.idempotencyKey()), request.reasonCode()));
    }
}
