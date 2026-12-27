package com.ebenyra.experiencequery.config;

import java.net.URI;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param board where S14 is read for a rebuild
 * @param scopes the books of the view, each as {@code tenant/book}
 */
@ConfigurationProperties("ebenyra.experience")
public record ExperienceProperties(Owner board, List<String> scopes, List<String> mainProfiles) {

    public record Owner(URI url, String token) {}

    public ExperienceProperties {
        if (board == null || scopes == null || scopes.isEmpty()) {
            throw new IllegalStateException("The board owner and the scopes of the view are required");
        }
        scopes = List.copyOf(scopes);
        mainProfiles = mainProfiles == null ? List.of() : List.copyOf(mainProfiles);
    }
}
