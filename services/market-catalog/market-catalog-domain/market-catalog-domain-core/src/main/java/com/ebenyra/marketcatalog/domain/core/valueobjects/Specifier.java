package com.ebenyra.marketcatalog.domain.core.valueobjects;

/** A stated condition in its normalized form: equal conditions have equal values. */
public record Specifier(String name, SpecifierKind kind, String value) {}
