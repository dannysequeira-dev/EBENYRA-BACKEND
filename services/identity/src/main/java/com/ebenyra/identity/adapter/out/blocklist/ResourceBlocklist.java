package com.ebenyra.identity.adapter.out.blocklist;

import com.ebenyra.identity.application.port.Blocklist;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Collectors;

/** The bundled list of common passwords, read once. A missing list stops the start. */
public final class ResourceBlocklist implements Blocklist {

    private final Set<String> common;

    public ResourceBlocklist() {
        try (InputStream list = ResourceBlocklist.class.getResourceAsStream("/identity-data/common-passwords.txt")) {
            if (list == null) {
                throw new IllegalStateException("The list of common passwords is missing");
            }
            common = new BufferedReader(new InputStreamReader(list, StandardCharsets.UTF_8))
                    .lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .collect(Collectors.toUnmodifiableSet());
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }

    @Override
    public boolean contains(String lowerCasePassword) {
        return common.contains(lowerCasePassword);
    }
}
