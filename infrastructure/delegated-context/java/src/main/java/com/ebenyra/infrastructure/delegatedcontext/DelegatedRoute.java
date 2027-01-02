package com.ebenyra.infrastructure.delegatedcontext;

import java.util.function.BiFunction;

/**
 * One route that a delegating caller may use. A route without an entry is refused to it.
 *
 * @param path the internal path; a segment in braces stands for one segment
 * @param operation null on a reading route
 * @param operationKey the idempotency identity from the body and the raw query; null on a reading route
 */
public record DelegatedRoute(
        String method, String path, String operation, BiFunction<byte[], String, String> operationKey) {

    public static DelegatedRoute read(String method, String path) {
        return new DelegatedRoute(method, path, null, null);
    }

    public static DelegatedRoute mutate(
            String method, String path, String operation, BiFunction<byte[], String, String> operationKey) {
        return new DelegatedRoute(method, path, operation, operationKey);
    }

    /** Against the raw path, so that an encoded form of it matches nothing. */
    boolean matches(String requestMethod, String rawPath) {
        if (!method.equals(requestMethod)) {
            return false;
        }
        String[] expected = path.split("/", -1);
        String[] actual = rawPath.split("/", -1);
        if (expected.length != actual.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            boolean variable = expected[i].startsWith("{") && expected[i].endsWith("}");
            if (variable ? !actual[i].matches("[A-Za-z0-9_:-]+") : !expected[i].equals(actual[i])) {
                return false;
            }
        }
        return true;
    }
}
