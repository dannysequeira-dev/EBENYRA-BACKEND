package com.ebenyra.recoverycontrol.domain;

/**
 * The decision that two valid approvals exist for one lift request, which the control plane then signs.
 *
 * @param approvalsDigest the pair of approvals, as {@link ApprovalPolicy#digestOf} identifies it
 */
public record LiftDecision(
        String requestDigest,
        String approvalsDigest,
        String technicalDigest,
        String financialDigest,
        int trustVersion) {}
