package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.UUID;

/** A board whose authority is about to lapse. */
public record DueAuthority(Scope scope, UUID eventId) {}
