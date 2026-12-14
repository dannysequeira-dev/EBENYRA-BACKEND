package com.ebenyra.archfixtures.violations.escapingtrust;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FileReadingVerifier {

    public byte[] anchor() throws IOException {
        return Files.readAllBytes(Path.of("anchor"));
    }
}
