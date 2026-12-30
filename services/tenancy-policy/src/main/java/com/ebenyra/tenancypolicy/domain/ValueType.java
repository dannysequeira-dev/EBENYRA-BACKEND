package com.ebenyra.tenancypolicy.domain;

/** The shape of a policy value. Every value is stored as canonical text. */
public enum ValueType {
    SET,
    FLAG,
    NUMBER,
    ASSURANCE,
    TEXT
}
