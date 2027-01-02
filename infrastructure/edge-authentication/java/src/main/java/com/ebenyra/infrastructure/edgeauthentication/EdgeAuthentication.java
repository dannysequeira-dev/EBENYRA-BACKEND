package com.ebenyra.infrastructure.edgeauthentication;

/** How a route of the edge is authenticated. Every route states one; there is no exempt path. */
public enum EdgeAuthentication {
    /** A legacy route: a workload bearer token, judged by ServiceAuthFilter as before. */
    WORKLOAD,
    /** The session cookie of the audience. */
    SESSION,
    /** The session cookie if there is one; the owner then judges an anonymous request. */
    SESSION_OR_ANONYMOUS,
    /** No session yet: sign-in, registration and recovery. A change still needs the origin and the header. */
    SIGN_IN,
    /** The return from a provider: a navigation from another site, protected by the pre-login cookie and the state. */
    CALLBACK
}
