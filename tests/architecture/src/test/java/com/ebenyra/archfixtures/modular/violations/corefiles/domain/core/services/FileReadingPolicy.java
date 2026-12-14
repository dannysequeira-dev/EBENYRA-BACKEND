package com.ebenyra.archfixtures.modular.violations.corefiles.domain.core.services;

import java.nio.file.Files;
import java.nio.file.Path;

public final class FileReadingPolicy {

    public boolean allowed() {
        return Files.exists(Path.of("allowed"));
    }
}
