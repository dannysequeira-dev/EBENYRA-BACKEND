package com.ebenyra.archfixtures.violations.applicationfiles.application;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FileWritingUseCase {

    public void remember(Path path) throws IOException {
        Files.writeString(path, "state");
    }
}
