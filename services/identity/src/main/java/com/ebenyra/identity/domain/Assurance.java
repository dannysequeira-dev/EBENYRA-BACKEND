package com.ebenyra.identity.domain;

/** Internal levels. The policy names are used only to compare, without claiming equivalence to a standard. */
public enum Assurance {
    L1("AAL1"),
    L2("AAL2"),
    L3("AAL3");

    private final String policyName;

    Assurance(String policyName) {
        this.policyName = policyName;
    }

    /** An unknown requirement denies. */
    public boolean meets(String required) {
        for (Assurance level : values()) {
            if (level.policyName.equals(required)) {
                return ordinal() >= level.ordinal();
            }
        }
        return false;
    }
}
