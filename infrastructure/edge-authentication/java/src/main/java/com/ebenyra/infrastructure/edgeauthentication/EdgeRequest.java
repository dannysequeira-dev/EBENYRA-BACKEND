package com.ebenyra.infrastructure.edgeauthentication;

/**
 * What the browser brought to a route of the edge, checked for its form and origin only. Nothing here is proven: S02
 * judges every handle. It is never logged.
 *
 * @param host the host of the request, without port, in lower case
 * @param handle the session cookie of the audience, or null
 * @param device the device cookie of the audience, or null
 * @param browserToken the pre-login cookie of a provider sign-in, or null
 * @param source the address of the connection
 */
public record EdgeRequest(
        EdgeAudience audience, String host, String handle, String device, String browserToken, String source) {

    /** Request attribute under which the filter hands this on. */
    public static final String ATTRIBUTE = "ebenyra.edge";

    @Override
    public String toString() {
        return "EdgeRequest[" + audience + " " + host + "]";
    }
}
