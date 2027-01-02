package com.ebenyra.identity.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.Administration;
import com.ebenyra.identity.application.Call;
import com.ebenyra.identity.application.Commanding;
import com.ebenyra.identity.application.SecurityFeeds;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.MDC;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administration of staff, by the edge with the handle of the person, and the calls of the services that witness S02.
 */
@RestController
@RequestMapping("/internal/v1/identity")
public class AdministrationController {

    public record GrantRequest(UUID role, String scope, UUID scopeId, Instant expiresAt) {
        GrantSpec spec() {
            try {
                return new GrantSpec(role, Grant.Scope.valueOf(String.valueOf(scope)), scopeId, expiresAt);
            } catch (IllegalArgumentException invalid) {
                throw Problem.invalid("GRANT_INVALID", "The grant is not valid");
            }
        }
    }

    /**
     * One body for every command: each reads the fields that it needs. The handle is the person's, the source the
     * address that the edge saw.
     */
    public record Command(
            String handle,
            String source,
            UUID tenantId,
            UUID subjectId,
            UUID actorRef,
            UUID bookId,
            UUID operatorId,
            String email,
            List<GrantRequest> grants,
            GrantRequest grant,
            String kind,
            UUID roleId,
            String name,
            Boolean independent,
            List<String> usable,
            List<String> delegable,
            Boolean approve,
            List<UUID> subjects,
            String incident,
            String reason,
            String publicKey,
            String fingerprint,
            String holderOne,
            String holderTwo,
            String possession,
            String previous,
            UUID first,
            UUID second,
            Integer hours,
            List<UUID> revoke,
            String statement,
            String signature) {
        public Command {
            grants = grants == null ? List.of() : List.copyOf(grants);
            usable = usable == null ? List.of() : List.copyOf(usable);
            delegable = delegable == null ? List.of() : List.copyOf(delegable);
            subjects = subjects == null ? List.of() : List.copyOf(subjects);
            revoke = revoke == null ? List.of() : List.copyOf(revoke);
        }
    }

    private final Administration administration;
    private final Commanding commanding;
    private final SecurityFeeds feeds;

    public AdministrationController(Administration administration, Commanding commanding, SecurityFeeds feeds) {
        this.administration = administration;
        this.commanding = commanding;
        this.feeds = feeds;
    }

    private Map<String, Object> submit(
            Caller caller, Command command, String kind, UUID tenantId, Map<String, String> data) {
        Map<String, String> all = new HashMap<>(data);
        all.put("statement", command.statement());
        all.put("signature", command.signature());
        return administration.submit(call(caller, command), command.handle(), kind, tenantId, all);
    }

    private static Map<String, String> data(Object... pairs) {
        Map<String, String> data = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                data.put((String) pairs[i], pairs[i + 1].toString());
            }
        }
        return data;
    }

    /** A tenant names a person by the reference that it was given, the platform by the subject (F012-08). */
    private static String personName(Command command) {
        return command.actorRef() == null ? "subject" : "actor";
    }

    private static UUID person(Command command) {
        return needed(command.actorRef() == null ? command.subjectId() : command.actorRef());
    }

    private static <T> T needed(T value) {
        if (value == null) {
            throw Problem.invalid("COMMAND_INVALID", "A field of the command is missing");
        }
        return value;
    }

    private static String words(List<?> values) {
        return values.stream().map(String::valueOf).collect(Collectors.joining(" "));
    }

    @PostMapping("/invitations")
    public Map<String, Object> invite(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        if (command.grants().isEmpty() || command.grants().size() > 10) {
            throw Problem.invalid("GRANTS_INVALID", "The grants are not valid");
        }
        return submit(
                caller,
                command,
                "INVITE",
                command.tenantId(),
                data(
                        "email", LoginName.of(command.email()).value(),
                        "grants",
                                words(command.grants().stream()
                                        .map(grant -> grant.spec().encode())
                                        .toList())));
    }

    @PostMapping("/grants")
    public Map<String, Object> grant(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return submit(
                caller,
                command,
                "GRANT",
                command.tenantId(),
                data(
                        personName(command),
                        person(command),
                        "grant",
                        needed(command.grant()).spec().encode()));
    }

    @PostMapping("/grants/{grantId}/revocation")
    public Map<String, Object> revoke(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID grantId,
            @RequestBody Command command) {
        return submit(caller, command, "REVOKE", command.tenantId(), data("grant", grantId));
    }

    @PostMapping("/grants/{grantId}/confirmation")
    public Map<String, Object> confirm(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID grantId,
            @RequestBody Command command) {
        return submit(caller, command, "CONFIRM", command.tenantId(), data("grant", grantId));
    }

    @PostMapping("/restrictions")
    public Map<String, Object> restrict(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return submit(
                caller,
                command,
                "RESTRICT",
                needed(command.tenantId()),
                data(personName(command), person(command), "kind", command.kind(), "book", command.bookId()));
    }

    @PostMapping("/restrictions/{restrictionId}/lifting")
    public Map<String, Object> lift(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID restrictionId,
            @RequestBody Command command) {
        return submit(caller, command, "LIFT", needed(command.tenantId()), data("restriction", restrictionId));
    }

    @PostMapping("/roles")
    public Map<String, Object> role(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return submit(
                caller,
                command,
                "ROLE",
                needed(command.tenantId()),
                data(
                        "role", command.roleId(),
                        "name", command.name(),
                        "independent", command.independent(),
                        "usable", words(command.usable()),
                        "delegable", words(command.delegable())));
    }

    @PostMapping("/roles/{roleId}/withdrawal")
    public Map<String, Object> withdraw(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID roleId,
            @RequestBody Command command) {
        return submit(caller, command, "ROLE_WITHDRAW", needed(command.tenantId()), data("role", roleId));
    }

    @PostMapping("/staff-subjects/{subjectId}/{action:lock|disable|unlock|enable|factor-reset}")
    public Map<String, Object> staffSubject(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID subjectId,
            @PathVariable String action,
            @RequestBody Command command) {
        return submit(
                caller,
                command,
                action.toUpperCase(java.util.Locale.ROOT).replace('-', '_'),
                null,
                data("subject", subjectId));
    }

    @PostMapping("/tenants/{tenantId}/recovery-key")
    public Map<String, Object> recoveryKey(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID tenantId,
            @RequestBody Command command) {
        return submit(
                caller,
                command,
                "KEY",
                tenantId,
                data(
                        "publicKey", command.publicKey(),
                        "fingerprint", command.fingerprint(),
                        "holderOne", command.holderOne(),
                        "holderTwo", command.holderTwo(),
                        "possession", command.possession(),
                        "previous", command.previous()));
    }

    @PostMapping("/tenants/{tenantId}/recovery-administrators")
    public Map<String, Object> recoveryAdministrators(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID tenantId,
            @RequestBody Command command) {
        return submit(
                caller,
                command,
                "RECOVERY_OPEN",
                tenantId,
                data(
                        "first", needed(command.first()),
                        "second", needed(command.second()),
                        "hours", command.hours(),
                        "reason", command.reason(),
                        "revoke", words(command.revoke())));
    }

    @PostMapping("/tenants/{tenantId}/appointments")
    public Map<String, Object> appoint(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID tenantId,
            @RequestBody Command command) {
        needed(command.statement());
        return submit(caller, command, "APPOINT", tenantId, Map.of());
    }

    @PostMapping("/changes/{changeId}/decision")
    public Map<String, Object> decide(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID changeId,
            @RequestBody Command command) {
        return administration.decide(
                call(caller, command), command.handle(), command.tenantId(), changeId, needed(command.approve()));
    }

    @PostMapping("/changes/query")
    public Map<String, Object> changes(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return commanding.pending(call(caller, command), command.handle(), command.tenantId());
    }

    @PostMapping("/roles/query")
    public Map<String, Object> roles(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return commanding.roles(call(caller, command), command.handle(), needed(command.tenantId()));
    }

    @PostMapping("/grants/query")
    public Map<String, Object> grants(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return commanding.grants(call(caller, command), command.handle(), command.tenantId(), command.bookId());
    }

    @PostMapping("/staff-sessions/revocations")
    public Map<String, Object> revocations(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        return commanding.endSessions(
                call(caller, command),
                command.handle(),
                command.subjects(),
                command.tenantId(),
                command.incident(),
                command.reason());
    }

    /** Asked by S01 before a book changes operator, which widens the scopes of an operator. */
    @PostMapping("/operator-change-effects")
    public Map<String, Object> operatorChange(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Command command) {
        require(caller, "identity:operator-change");
        int conflicts = commanding.conflictsAfterOperatorChange(
                needed(command.tenantId()), needed(command.bookId()), needed(command.operatorId()));
        return Map.of("permitted", conflicts == 0, "conflicts", conflicts);
    }

    @GetMapping("/security-chain")
    public SecurityFeeds.Chain chain(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam(defaultValue = "0") long number) {
        require(caller, "identity:security-chain.read");
        return feeds.chain(number);
    }

    @GetMapping("/staff-security-facts")
    public SecurityFeeds.SubjectPage staffSecurity(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(required = false) Long epoch,
            @RequestParam(defaultValue = "0") long after) {
        require(caller, "identity:staff-security.read");
        return feeds.staffSecurity(epoch, after);
    }

    @GetMapping("/player-security-facts")
    public SecurityFeeds.SubjectPage playerSecurity(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(required = false) Long epoch,
            @RequestParam(defaultValue = "0") long after) {
        require(caller, "identity:player-security.read");
        return feeds.playerSecurity(epoch, after);
    }

    @GetMapping("/tenant-recovery")
    public Map<String, Object> tenantRecovery(@RequestAttribute(Caller.ATTRIBUTE) Caller caller) {
        require(caller, "identity:tenant-recovery.read");
        return feeds.tenantRecovery();
    }

    private static void require(Caller caller, String permission) {
        if (!caller.has(permission)) {
            throw Problem.forbidden();
        }
    }

    private static Call call(Caller caller, Command command) {
        require(caller, "identity:edge");
        return new Call(caller.name(), MDC.get(CorrelationFilter.MDC_KEY), command.source());
    }
}
