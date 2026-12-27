package com.ebenyra.infrastructure.platform;

/**
 * One exact path that a service authenticates itself, by a single-use ticket, because its client cannot send a bearer
 * header. Nothing else is exempt. Only the live gateway may declare one; the architecture gate holds that.
 */
public record SelfAuthenticatedPath(String path) {}
