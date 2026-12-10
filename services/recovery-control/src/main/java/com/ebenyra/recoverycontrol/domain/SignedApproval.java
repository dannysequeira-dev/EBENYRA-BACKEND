package com.ebenyra.recoverycontrol.domain;

/**
 * An approval statement with the signature submitted for it. Neither says that the signature is good.
 *
 * @param signature Base64
 */
public record SignedApproval(ApprovalStatement statement, String signature) {}
