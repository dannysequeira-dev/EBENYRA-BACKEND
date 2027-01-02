package com.ebenyra.apigateway.domain;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One operation that a person may reach through the gateway (Spec 012, contracts/gateway-realtime.md). Unlike a legacy
 * {@link Route} it carries no bearer token of the caller: S02 judges the person.
 *
 * @param path the public path, where {@code {id}}, {@code {name}} and {@code {action}} stand for one segment
 * @param target the path of the service behind it
 * @param inject the fields that the gateway states itself in the body of a call to S02
 * @param write whether a delegated operation changes something
 * @param scoped whether staff have to name the scope they act in
 * @param operation the name that a changing context is bound to (F012-01), or null
 */
public record EdgeOperation(
        String method,
        String path,
        Audience audience,
        Door door,
        Kind kind,
        String upstream,
        String target,
        Set<Field> inject,
        boolean write,
        boolean scoped,
        List<String> required,
        List<String> optional,
        String operation,
        Key key) {

    public enum Audience {
        PLAYER,
        STAFF
    }

    public enum Door {
        SESSION,
        SESSION_OR_ANONYMOUS,
        SIGN_IN,
        CALLBACK
    }

    public enum Kind {
        /** A call of S02 as itself, with the handle of the person. */
        IDENTITY,
        /** A call of an owner with a context of S02. */
        DELEGATED,
        CALLBACK,
        SIGN_OUT
    }

    /** What S02 needs in a body and a browser must never state. */
    public enum Field {
        HANDLE,
        HOST,
        SOURCE,
        DEVICE,
        PREVIOUS
    }

    /** Where the identity of a change comes from. */
    public enum Key {
        NONE,
        /** {@code idempotencyKey} of the body. */
        BODY,
        /** Derived from tenant, book, resource, expected version and body (C5 clarification). */
        DERIVED
    }

    public EdgeOperation {
        inject = Set.copyOf(inject);
        required = List.copyOf(required);
        optional = List.copyOf(optional);
    }

    private static final String IDENTIFIER = "([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})";
    private static final String NAME = "([A-Za-z0-9][A-Za-z0-9._-]{0,63})";
    private static final String ACTION = "(lock|disable|unlock|enable|factor-reset)";

    public Pattern pattern() {
        return Pattern.compile(
                path.replace("{id}", IDENTIFIER).replace("{name}", NAME).replace("{action}", ACTION));
    }
}
