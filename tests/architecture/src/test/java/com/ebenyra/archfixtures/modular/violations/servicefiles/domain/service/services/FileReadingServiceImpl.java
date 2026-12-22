package com.ebenyra.archfixtures.modular.violations.servicefiles.domain.service.services;

import java.nio.file.Files;
import java.nio.file.Path;

public final class FileReadingServiceImpl {

    public boolean allowed() {
        return Files.exists(Path.of("allowed"));
    }
}
