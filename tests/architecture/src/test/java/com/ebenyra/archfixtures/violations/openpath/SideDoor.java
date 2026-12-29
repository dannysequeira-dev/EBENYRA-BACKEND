package com.ebenyra.archfixtures.violations.openpath;

import com.ebenyra.infrastructure.platform.SelfAuthenticatedPath;

/** A path exempted from bearer authentication outside the live gateway. */
public class SideDoor {

    public SelfAuthenticatedPath open() {
        return new SelfAuthenticatedPath("/internal/v1/side-door");
    }
}
