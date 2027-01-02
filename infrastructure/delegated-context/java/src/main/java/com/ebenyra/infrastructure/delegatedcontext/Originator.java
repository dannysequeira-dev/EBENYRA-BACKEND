package com.ebenyra.infrastructure.delegatedcontext;

import java.util.UUID;

/**
 * The person behind a delegated call, beside the workload that is the actor. History stores both; nothing is
 * authorized by this value.
 *
 * @param subject the tenant-scoped actor reference for staff outside platform scope, else the opaque identifier
 */
public record Originator(String kind, String subject, UUID decisionId, long grantVersion) {

    /** Request attribute that carries the originator of a verified context. */
    public static final String ATTRIBUTE = "ebenyra.originator";
}
