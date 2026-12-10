package com.ebenyra.recoverycontrol.domain;

import java.util.UUID;

/** An approval as the control plane holds it. */
public record KeptApproval(UUID id, SignedApproval approval) {}
