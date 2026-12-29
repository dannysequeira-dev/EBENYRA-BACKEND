package com.ebenyra.probabilitymodel.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.UUID;

/** The definition under which versions are kept. */
public record Model(UUID id, String name, int latestVersion) {

    public Model {
        if (name == null || name.isBlank() || name.length() > 200) {
            throw Problem.invalid("INVALID_MODEL", "A name of at most 200 characters is required");
        }
    }
}
