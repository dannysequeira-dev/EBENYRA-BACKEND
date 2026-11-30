package com.ebenyra.archfixtures.violations.domainfiles.domain;

import java.nio.file.Path;

public final class FileReadingRule {

    public boolean allows(Path path) {
        return path != null;
    }
}
