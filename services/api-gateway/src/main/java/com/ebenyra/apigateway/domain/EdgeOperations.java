package com.ebenyra.apigateway.domain;

import static com.ebenyra.apigateway.domain.EdgeOperation.Field.DEVICE;
import static com.ebenyra.apigateway.domain.EdgeOperation.Field.HANDLE;
import static com.ebenyra.apigateway.domain.EdgeOperation.Field.HOST;
import static com.ebenyra.apigateway.domain.EdgeOperation.Field.PREVIOUS;
import static com.ebenyra.apigateway.domain.EdgeOperation.Field.SOURCE;

import com.ebenyra.apigateway.domain.EdgeOperation.Audience;
import com.ebenyra.apigateway.domain.EdgeOperation.Door;
import com.ebenyra.apigateway.domain.EdgeOperation.Field;
import com.ebenyra.apigateway.domain.EdgeOperation.Key;
import com.ebenyra.apigateway.domain.EdgeOperation.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * The operations of people: sign-in, the own account, organization, access, players, the board and the reads of a book.
 * Nothing else exists.
 */
public final class EdgeOperations {

    public static final String IDENTITY = "identity";
    public static final String TENANCY = "tenancy-policy";
    public static final String PLAYERS = "player-account";
    public static final String BOARD = "market-publication";
    public static final String READS = "experience-query";
    public static final String TRADING = "trading-operations";

    private static final String S02 = "/internal/v1/identity";
    private static final String S01 = "/internal/v1/tenancy";
    private static final String S03 = "/internal/v1/player-accounts";

    private static final List<EdgeOperation> TABLE = List.copyOf(table());

    private EdgeOperations() {}

    public static List<EdgeOperation> all() {
        return List.copyOf(TABLE);
    }

    /** An operation with its path of the service behind it, identifiers filled in. */
    public record Match(EdgeOperation operation, String target) {}

    public static Optional<Match> find(String method, String path) {
        for (EdgeOperation operation : TABLE) {
            Matcher matcher = operation.pattern().matcher(path);
            if (operation.method().equals(method) && matcher.matches()) {
                String target = operation.target();
                for (int group = 1; group <= matcher.groupCount(); group++) {
                    target = target.replaceFirst("\\{(id|name|action)}", matcher.group(group));
                }
                return Optional.of(new Match(operation, target));
            }
        }
        return Optional.empty();
    }

    private static List<EdgeOperation> table() {
        List<EdgeOperation> all = new ArrayList<>();
        for (Audience audience : Audience.values()) {
            signIn(all, audience);
        }
        staffSignIn(all);
        account(all);
        organization(all);
        access(all);
        players(all);
        board(all);
        reads(all);
        trading(all);
        return List.copyOf(all);
    }

    /** S02 calls that both audiences have. The host is stated for players only: no host means the staff host. */
    private static void signIn(List<EdgeOperation> all, Audience audience) {
        String auth = "/" + audience.name().toLowerCase(Locale.ROOT) + "/v1/auth";
        String me = "/" + audience.name().toLowerCase(Locale.ROOT) + "/v1/me";
        identity(all, audience, Door.SIGN_IN, auth + "/sessions", "/sessions", HOST, SOURCE, DEVICE, PREVIOUS);
        identity(
                all,
                audience,
                Door.SIGN_IN,
                auth + "/sessions/factor",
                "/sessions/factor",
                HOST,
                SOURCE,
                DEVICE,
                PREVIOUS);
        identity(all, audience, Door.SESSION, auth + "/sessions/step-up", "/sessions/step-up", HANDLE, HOST, SOURCE);
        identity(
                all,
                audience,
                Door.SESSION,
                auth + "/sessions/confirmation",
                "/sessions/confirmation",
                HANDLE,
                HOST,
                SOURCE);
        identity(
                all,
                audience,
                Door.SESSION,
                auth + "/sessions/confirmation/completion",
                "/sessions/confirmation/completion",
                HANDLE,
                HOST,
                SOURCE);
        identity(all, audience, Door.SESSION, auth + "/password", "/password", HANDLE, HOST, SOURCE);
        identity(all, audience, Door.SESSION, auth + "/methods", "/methods", HANDLE, HOST, SOURCE);
        identity(all, audience, Door.SESSION, auth + "/methods/unlink", "/methods/unlink", HANDLE, HOST, SOURCE);
        identity(
                all,
                audience,
                Door.SESSION,
                auth + "/methods/password/removal",
                "/methods/password/removal",
                HANDLE,
                HOST,
                SOURCE);
        identity(all, audience, Door.SESSION, auth + "/factors/totp", "/factors/totp", HANDLE, HOST, SOURCE);
        identity(
                all,
                audience,
                Door.SESSION,
                auth + "/factors/totp/confirmation",
                "/factors/totp/confirmation",
                HANDLE,
                HOST,
                SOURCE);
        identity(
                all,
                audience,
                Door.SESSION,
                auth + "/factors/totp/removal",
                "/factors/totp/removal",
                HANDLE,
                HOST,
                SOURCE);
        read(all, audience, me + "/session", "/sessions/current", HANDLE, HOST, SOURCE);
        read(all, audience, me + "/sessions", "/sessions/list", HANDLE, HOST, SOURCE);
        identity(all, audience, Door.SESSION, me + "/sessions/end", "/sessions/end", HANDLE, HOST, SOURCE);
        signOut(all, audience, me + "/sessions/sign-out", "/sessions/sign-out");
        signOut(all, audience, me + "/sessions/sign-out-all", "/sessions/sign-out-all");
        if (audience == Audience.PLAYER) {
            identity(all, audience, Door.SIGN_IN, auth + "/registrations", "/registrations", HOST, SOURCE);
            identity(all, audience, Door.SIGN_IN, auth + "/verifications", "/verifications", HOST, SOURCE);
            identity(all, audience, Door.SIGN_IN, auth + "/recoveries", "/recoveries", HOST, SOURCE);
            identity(
                    all,
                    audience,
                    Door.SIGN_IN,
                    auth + "/recoveries/completions",
                    "/recoveries/completions",
                    HOST,
                    SOURCE);
            identity(
                    all,
                    audience,
                    Door.SESSION_OR_ANONYMOUS,
                    auth + "/federated/start",
                    "/federated/start",
                    HANDLE,
                    HOST,
                    SOURCE);
            identity(
                    all,
                    audience,
                    Door.SIGN_IN,
                    auth + "/federated/registrations",
                    "/federated/registrations",
                    HOST,
                    SOURCE);
            all.add(new EdgeOperation(
                    "GET",
                    auth + "/federated/callback",
                    audience,
                    Door.CALLBACK,
                    Kind.CALLBACK,
                    IDENTITY,
                    S02 + "/federated/complete",
                    Set.of(HOST, SOURCE, DEVICE),
                    true,
                    false,
                    List.of(),
                    List.of(),
                    null,
                    Key.NONE));
        }
    }

    private static void staffSignIn(List<EdgeOperation> all) {
        String auth = "/staff/v1/auth";
        identity(
                all,
                Audience.STAFF,
                Door.SIGN_IN,
                auth + "/sessions/passkey/options",
                "/sessions/passkey/options",
                SOURCE);
        identity(
                all,
                Audience.STAFF,
                Door.SIGN_IN,
                auth + "/sessions/passkey",
                "/sessions/passkey",
                SOURCE,
                DEVICE,
                PREVIOUS);
        identity(
                all,
                Audience.STAFF,
                Door.SESSION,
                auth + "/sessions/step-up/passkey",
                "/sessions/step-up/passkey",
                HANDLE,
                SOURCE);
        identity(
                all,
                Audience.STAFF,
                Door.SESSION,
                auth + "/factors/passkeys/options",
                "/factors/passkeys/options",
                HANDLE);
        identity(all, Audience.STAFF, Door.SESSION, auth + "/factors/passkeys", "/factors/passkeys", HANDLE, SOURCE);
        identity(
                all,
                Audience.STAFF,
                Door.SESSION,
                auth + "/factors/passkeys/removal",
                "/factors/passkeys/removal",
                HANDLE,
                SOURCE);
        identity(
                all,
                Audience.STAFF,
                Door.SIGN_IN,
                auth + "/invitations/preparation",
                "/invitations/preparation",
                SOURCE);
        identity(
                all, Audience.STAFF, Door.SIGN_IN, auth + "/invitations/acceptance", "/invitations/acceptance", SOURCE);
        identity(
                all,
                Audience.STAFF,
                Door.SESSION,
                auth + "/invitations/acceptance/signed-in",
                "/invitations/acceptance/signed-in",
                HANDLE,
                SOURCE);
        read(all, Audience.STAFF, "/staff/v1/me/scopes", "/sessions/scopes", HANDLE);
    }

    private static void account(List<EdgeOperation> all) {
        String base = "/player/v1/me/account";
        delegated(
                all, "GET", Audience.PLAYER, base, PLAYERS, S03 + "/me", List.of("account:self.read"), List.of(), null);
        delegated(
                all,
                "GET",
                Audience.PLAYER,
                base + "/preferences",
                PLAYERS,
                S03 + "/me/preferences",
                List.of("account:self.read"),
                List.of(),
                null);
        delegated(
                all,
                "POST",
                Audience.PLAYER,
                base,
                PLAYERS,
                S03 + "/me",
                List.of("account:self.join"),
                List.of(),
                "s03.account.join");
        delegated(
                all,
                "POST",
                Audience.PLAYER,
                base + "/preferences",
                PLAYERS,
                S03 + "/me/preferences",
                List.of("account:self.update"),
                List.of(),
                "s03.account.preferences");
        delegated(
                all,
                "POST",
                Audience.PLAYER,
                base + "/protection",
                PLAYERS,
                S03 + "/me/protection",
                List.of("account:self.protect"),
                List.of(),
                "s03.account.protect");
        delegated(
                all,
                "POST",
                Audience.PLAYER,
                base + "/closure",
                PLAYERS,
                S03 + "/me/closure",
                List.of("account:self.close"),
                List.of(),
                "s03.account.close");
    }

    private static void organization(List<EdgeOperation> all) {
        change(all, "/tenants", "tenant.create", "tenancy:tenant.write");
        change(all, "/tenants/{id}/state", "tenant.state", "tenancy:tenant.write");
        change(all, "/operators", "operator.create", "tenancy:org.write");
        change(all, "/operators/{id}/state", "operator.state", "tenancy:org.write");
        change(all, "/capital-pools", "capital-pool.create", "tenancy:org.write");
        change(all, "/books", "book.create", "tenancy:org.write");
        change(all, "/books/{id}/brands", "brand.create", "tenancy:org.write");
        change(all, "/books/{id}/operator", "book.operator", "tenancy:org.write");
        change(all, "/books/{id}/jurisdiction", "book.jurisdiction", "tenancy:book.configure");
        change(all, "/books/{id}/products", "book.products", "tenancy:book.configure");
        change(all, "/books/{id}/realm", "book.realm", "tenancy:book.configure");
        change(all, "/books/{id}/scope-rollouts", "book.rollout", "tenancy:book.rollout");
        change(all, "/books/{id}/activation", "book.activate", "tenancy:book.activate");
        change(all, "/books/{id}/closure", "book.close", "tenancy:book.activate");
        change(all, "/books/{id}/suspension", "book.suspend", "tenancy:book.suspend");
        change(all, "/policies/{name}/versions", "policy.version", "tenancy:policy.write");
        change(all, "/policies/{name}/versions/{name}/submission", "policy.submit", "tenancy:policy.write");
        change(all, "/policies/{name}/versions/{name}/withdrawal", "policy.withdraw", "tenancy:policy.write");
        change(all, "/domains", "domain.bind", "tenancy:domain.write");
        change(all, "/domains/{id}/proof", "domain.prove", "tenancy:domain.write");
        change(all, "/domains/{id}/release", "domain.release", "tenancy:domain.write");
        delegated(
                all,
                "POST",
                Audience.STAFF,
                "/staff/v1/organization/changes/{id}/decision",
                TENANCY,
                S01 + "/changes/{id}/decision",
                List.of("tenancy:change.approve"),
                // The owner may ask standing authority of the approver for what the change itself takes.
                List.of(
                        "tenancy:tenant.write",
                        "tenancy:org.write",
                        "tenancy:book.configure",
                        "tenancy:book.activate",
                        "tenancy:domain.write",
                        "tenancy:policy.write"),
                "s01.change.decide");
        delegated(
                all,
                "GET",
                Audience.STAFF,
                "/staff/v1/organization/policies/effective",
                TENANCY,
                S01 + "/policies/effective",
                List.of("tenancy:policy.read"),
                List.of(),
                null);
        delegated(
                all,
                "GET",
                Audience.STAFF,
                "/staff/v1/organization/changes/{id}",
                TENANCY,
                S01 + "/changes/{id}",
                List.of("tenancy:policy.read"),
                List.of("tenancy:change.approve"),
                null);
    }

    private static void change(List<EdgeOperation> all, String suffix, String operation, String permission) {
        delegated(
                all,
                "POST",
                Audience.STAFF,
                "/staff/v1/organization" + suffix,
                TENANCY,
                S01 + suffix,
                List.of(permission),
                List.of(),
                "s01." + operation);
    }

    /** Administration of staff at S02, which judges the handle itself. */
    private static void access(List<EdgeOperation> all) {
        for (String suffix : List.of(
                "/invitations",
                "/grants",
                "/grants/{id}/revocation",
                "/grants/{id}/confirmation",
                "/restrictions",
                "/restrictions/{id}/lifting",
                "/roles",
                "/roles/{id}/withdrawal",
                "/staff-subjects/{id}/{action}",
                "/tenants/{id}/recovery-key",
                "/tenants/{id}/recovery-administrators",
                "/tenants/{id}/appointments",
                "/changes/{id}/decision",
                "/changes/query",
                "/roles/query",
                "/grants/query",
                "/staff-sessions/revocations")) {
            all.add(new EdgeOperation(
                    "POST",
                    "/staff/v1/access" + suffix,
                    Audience.STAFF,
                    Door.SESSION,
                    Kind.IDENTITY,
                    IDENTITY,
                    S02 + suffix,
                    Set.of(HANDLE, SOURCE),
                    true,
                    true,
                    List.of(),
                    List.of(),
                    null,
                    Key.NONE));
        }
    }

    private static void players(List<EdgeOperation> all) {
        List<String> classes =
                List.of("players:restrict.commercial", "players:restrict.compliance", "players:restrict.protective");
        List<String> protective = List.of("players:restrict.protective");
        player(all, "GET", "", "players:read", List.of(), null);
        player(all, "GET", "/protective-requests", "players:case.open", List.of(), null);
        player(all, "GET", "/cases/{id}", "players:case.open", List.of(), null);
        player(all, "GET", "/changes/{id}", "players:read", protective, null);
        player(all, "GET", "/{id}", "players:read", List.of(), null);
        player(all, "GET", "/{id}/other-accounts", "players:cross-book.read", List.of("players:read"), null);
        player(all, "POST", "/cases", "players:case.open", List.of(), "case.open");
        player(
                all,
                "POST",
                "/cases/{id}/accounts/{id}/restriction",
                "players:case.open",
                List.of(
                        "players:restrict",
                        "players:restrict.commercial",
                        "players:restrict.compliance",
                        "players:restrict.protective"),
                "case.restrict");
        player(all, "POST", "/recovery-releases", "players:recovery.release", List.of(), "recovery.release");
        player(all, "POST", "/{id}/reveal", "players:reveal", List.of(), "account.reveal");
        player(all, "POST", "/{id}/profile", "players:profile.write", List.of(), "account.profile");
        player(all, "POST", "/{id}/restrictions", "players:restrict", classes, "account.restrict");
        player(all, "POST", "/{id}/suspension", "players:restrict", classes, "account.suspend");
        player(all, "POST", "/{id}/lifting", "players:release", List.of(), "account.lift");
        player(all, "POST", "/{id}/reopening", "players:release", List.of(), "account.reopen");
        player(all, "POST", "/{id}/closure", "players:close", protective, "account.staff-close");
        player(all, "POST", "/{id}/agent", "players:agent.assign", List.of(), "account.agent");
        player(all, "POST", "/lifting-changes/{id}/decision", "players:release", List.of(), "change.lifting");
        player(all, "POST", "/reopening-changes/{id}/decision", "players:release", List.of(), "change.reopening");
        // The approval of a protective closure takes the protective permission of the approver as well.
        player(all, "POST", "/closure-changes/{id}/decision", "players:close", protective, "change.closure");
        player(all, "POST", "/agent-changes/{id}/decision", "players:agent.assign", List.of(), "change.agent");
        player(
                all,
                "POST",
                "/recovery-release-changes/{id}/decision",
                "players:recovery.release",
                List.of(),
                "change.recovery-release");
    }

    /** Taking off and suspending need the protective permission; the owner asks the full one by direction. */
    private static void board(List<EdgeOperation> all) {
        String s14 = "/internal/v1";
        List<String> read = List.of("board:read");
        List<String> protect = List.of("board:withdraw");
        List<String> full = List.of("board:write");
        String staff = "/staff/v1";
        for (String[] route : new String[][] {
            {"/board/events/{id}", "s14.board.set"},
            {"/offers/{id}", "s14.offer.control"}
        }) {
            delegated(all, "GET", Audience.STAFF, staff + route[0], BOARD, s14 + route[0], read, List.of(), null);
            delegated(all, "POST", Audience.STAFF, staff + route[0], BOARD, s14 + route[0], protect, full, route[1]);
        }
        delegated(
                all,
                "POST",
                Audience.STAFF,
                staff + "/board/takedown",
                BOARD,
                s14 + "/board/takedown",
                protect,
                List.of(),
                "s14.board.takedown");
        delegated(all, "GET", Audience.STAFF, staff + "/board/live", BOARD, s14 + "/board/live", read, List.of(), null);
    }

    /** Reads of the view of one book; a player's may be anonymous where the book allows public browsing. */
    private static void reads(List<EdgeOperation> all) {
        for (String path : List.of(
                "/events",
                "/events/{id}",
                "/events/{id}/markets",
                "/markets/{id}/prices",
                "/sports/navigation",
                "/sports/{id}/competitions",
                "/competitions/{id}/seasons")) {
            all.add(new EdgeOperation(
                    "GET",
                    "/player/v1" + path,
                    Audience.PLAYER,
                    Door.SESSION_OR_ANONYMOUS,
                    Kind.DELEGATED,
                    READS,
                    "/v1" + path,
                    Set.of(),
                    false,
                    false,
                    List.of("experience:read"),
                    List.of(),
                    null,
                    Key.NONE));
        }
        delegated(
                all,
                "GET",
                Audience.STAFF,
                "/staff/v1/trading/ticker",
                READS,
                "/v1/staff/trading/ticker",
                List.of("trading:ticker"),
                List.of(),
                null);
    }

    /**
     * Trading. Suspending, locking and stopping need the protective permission, which whoever may price holds too; the
     * owner asks the full one by direction. A change without a key of its own has a derived one.
     */
    private static void trading(List<EdgeOperation> all) {
        String staff = "/staff/v1/trading";
        String s13 = "/internal/v1/trading";
        List<String> read = List.of("trading:read");
        List<String> protect = List.of("trading:protect");
        List<String> full = List.of("trading:instruct", "trading:publish");
        for (String path : List.of(
                "/suspensions",
                "/instructions/{id}",
                "/main-lines",
                "/history",
                "/locks",
                "/follow-rules",
                "/derivative-families",
                "/line-profiles",
                "/standing-work")) {
            delegated(all, "GET", Audience.STAFF, staff + path, TRADING, s13 + path, read, List.of(), null);
        }
        delegated(
                all,
                "POST",
                Audience.STAFF,
                staff + "/instructions",
                TRADING,
                s13 + "/instructions",
                List.of("trading:instruct"),
                List.of("trading:publish"),
                "s13.instruction.create");
        for (String[] route : new String[][] {
            {"/suspensions", "s13.suspension.set"},
            {"/locks", "s13.lock.set"},
            {"/follow-rules", "s13.follow-rule.set"},
            {"/derivative-families", "s13.family.set"}
        }) {
            derived(all, staff + route[0], s13 + route[0], protect, full, route[1]);
        }
        derived(
                all,
                staff + "/line-profiles",
                s13 + "/line-profiles",
                List.of("trading:configure"),
                List.of(),
                "s13.line-profile.set");
        derived(
                all,
                staff + "/responsibilities",
                s13 + "/responsibilities",
                full,
                List.of(),
                "s13.responsibility.take");
    }

    private static void derived(
            List<EdgeOperation> all,
            String path,
            String target,
            List<String> required,
            List<String> optional,
            String operation) {
        all.add(new EdgeOperation(
                "POST",
                path,
                Audience.STAFF,
                Door.SESSION,
                Kind.DELEGATED,
                TRADING,
                target,
                Set.of(),
                true,
                true,
                required,
                optional,
                operation,
                Key.DERIVED));
    }

    private static void player(
            List<EdgeOperation> all,
            String method,
            String suffix,
            String permission,
            List<String> optional,
            String operation) {
        delegated(
                all,
                method,
                Audience.STAFF,
                "/staff/v1/players" + suffix,
                PLAYERS,
                S03 + suffix,
                List.of(permission),
                optional,
                operation == null ? null : "s03." + operation);
    }

    private static void identity(
            List<EdgeOperation> all, Audience audience, Door door, String path, String target, Field... inject) {
        all.add(new EdgeOperation(
                "POST",
                path,
                audience,
                door,
                Kind.IDENTITY,
                IDENTITY,
                S02 + target,
                Set.of(inject),
                true,
                false,
                List.of(),
                List.of(),
                null,
                Key.NONE));
    }

    /** A read of the browser that S02 answers to a call with a body. */
    private static void read(List<EdgeOperation> all, Audience audience, String path, String target, Field... inject) {
        all.add(new EdgeOperation(
                "GET",
                path,
                audience,
                Door.SESSION,
                Kind.IDENTITY,
                IDENTITY,
                S02 + target,
                Set.of(inject),
                false,
                false,
                List.of(),
                List.of(),
                null,
                Key.NONE));
    }

    /** Without a session cookie only a sign-out that got no answer may be asked again; the edge decides that. */
    private static void signOut(List<EdgeOperation> all, Audience audience, String path, String target) {
        all.add(new EdgeOperation(
                "POST",
                path,
                audience,
                Door.SESSION_OR_ANONYMOUS,
                Kind.SIGN_OUT,
                IDENTITY,
                S02 + target,
                Set.of(HANDLE, HOST, SOURCE),
                true,
                false,
                List.of(),
                List.of(),
                null,
                Key.NONE));
    }

    private static void delegated(
            List<EdgeOperation> all,
            String method,
            Audience audience,
            String path,
            String upstream,
            String target,
            List<String> required,
            List<String> optional,
            String operation) {
        boolean write = operation != null;
        all.add(new EdgeOperation(
                method,
                path,
                audience,
                Door.SESSION,
                Kind.DELEGATED,
                upstream,
                target,
                Set.of(),
                write,
                audience == Audience.STAFF,
                required,
                optional,
                operation,
                write ? Key.BODY : Key.NONE));
    }
}
