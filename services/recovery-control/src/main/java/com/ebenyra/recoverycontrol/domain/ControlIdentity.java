package com.ebenyra.recoverycontrol.domain;

/** The environment and deployment that a control plane, and each of its statements, belongs to. */
public record ControlIdentity(String environment, String deployment) {}
