package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.LiftStatements;

/**
 * A lift approval with the signature submitted for it. Neither says that the signature is good.
 *
 * @param signature Base64
 */
public record SignedLiftApproval(LiftStatements.Approval statement, String signature) {}
