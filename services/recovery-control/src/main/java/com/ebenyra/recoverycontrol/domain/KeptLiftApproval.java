package com.ebenyra.recoverycontrol.domain;

import java.util.UUID;

/** A lift approval as the control plane holds it. */
public record KeptLiftApproval(UUID id, SignedLiftApproval approval) {}
