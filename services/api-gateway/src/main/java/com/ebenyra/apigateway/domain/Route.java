package com.ebenyra.apigateway.domain;

import java.util.regex.Pattern;

/**
 * One operation that may be reached through the gateway.
 *
 * @param permission what the caller needs here; holding it is the statement that the caller's token is meant for the
 *     service behind the route
 * @param path the public path, where {@code {id}} stands for one identifier and {@code {name}} for one stream name
 * @param target the path of the service behind it
 */
public record Route(String method, String path, String permission, String upstream, String target) {

    private static final String IDENTIFIER = "([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})";

    private static final String NAME = "([A-Za-z0-9][A-Za-z0-9._-]{0,63})";

    Pattern pattern() {
        return Pattern.compile(path.replace("{id}", IDENTIFIER).replace("{name}", NAME));
    }
}
