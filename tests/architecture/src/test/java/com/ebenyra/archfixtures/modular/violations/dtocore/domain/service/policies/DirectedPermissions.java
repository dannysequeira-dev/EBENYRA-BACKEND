package com.ebenyra.archfixtures.modular.violations.dtocore.domain.service.policies;

import com.ebenyra.archfixtures.modular.violations.dtocore.domain.core.valueobjects.Direction;

public final class DirectedPermissions {

    private DirectedPermissions() {}

    public static String of(Direction direction) {
        return "directed:" + direction.name();
    }
}
