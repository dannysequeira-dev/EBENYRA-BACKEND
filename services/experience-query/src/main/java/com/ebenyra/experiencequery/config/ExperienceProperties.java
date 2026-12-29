package com.ebenyra.experiencequery.config;

import com.ebenyra.experiencequery.domain.MarketGroups;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param board where S14 is read for a rebuild
 * @param scopes the books of the view, each as {@code tenant/book}
 */
@ConfigurationProperties("ebenyra.experience")
public record ExperienceProperties(
        Owner board,
        Owner events,
        Owner catalog,
        List<String> scopes,
        List<String> mainProfiles,
        List<UUID> sportOrder,
        Owner trading,
        Grouping grouping) {

    public record Owner(URI url, String token) {}

    /** The market groups of the books. Which templates and periods are which is a product decision. */
    public record Grouping(int version, List<Entry> markets) {
        public record Entry(
                UUID sportId, UUID templateId, int templateRevision, String periodCode, MarketGroups.Group group) {}

        public Grouping {
            markets = markets == null ? List.of() : List.copyOf(markets);
        }
    }

    public ExperienceProperties {
        if (board == null || events == null || catalog == null || scopes == null || scopes.isEmpty()) {
            throw new IllegalStateException("The owners and the scopes of the view are required");
        }
        scopes = List.copyOf(scopes);
        mainProfiles = mainProfiles == null ? List.of() : List.copyOf(mainProfiles);
        sportOrder = sportOrder == null ? List.of() : List.copyOf(sportOrder);
        // Without it the ticker shows published changes only.
        if (trading != null
                && (trading.url() == null || trading.url().toString().isEmpty())) {
            trading = null;
        }
    }
}
