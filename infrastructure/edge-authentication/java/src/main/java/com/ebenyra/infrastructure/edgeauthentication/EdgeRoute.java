package com.ebenyra.infrastructure.edgeauthentication;

import java.util.regex.Pattern;

/** One route and how it is authenticated, against the raw path as received. */
public record EdgeRoute(String method, Pattern path, EdgeAudience audience, EdgeAuthentication authentication) {}
