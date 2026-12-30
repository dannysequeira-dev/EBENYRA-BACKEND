package com.ebenyra.tenancypolicy.domain;

/** One value that the effective version of one bundle states. */
public record Statement(Level level, String bundle, int version, PolicyKey key, String value) {}
