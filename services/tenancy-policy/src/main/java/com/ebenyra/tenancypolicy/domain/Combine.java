package com.ebenyra.tenancypolicy.domain;

/** How the values that several levels state become one (F012-05). */
public enum Combine {
    INTERSECT,
    ANY_REQUIRES,
    MINIMUM,
    MAXIMUM,
    ALL_PERMIT,
    NEAREST,
    BINDING
}
