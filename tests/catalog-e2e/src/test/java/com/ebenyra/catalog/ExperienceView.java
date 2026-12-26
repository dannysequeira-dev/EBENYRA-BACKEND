package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.sha;

import com.ebenyra.experiencequery.ExperienceQueryApplication;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ConfigurableApplicationContext;

/** S35 over its own database, read as a player of the test book. */
final class ExperienceView {

    static final String PLAYER = "synthetic-player-token";

    private ExperienceView() {}

    static ConfigurableApplicationContext start(CatalogStack stack, String... extra) {
        String[] base = CatalogStack.arguments(
                "experience_query",
                MarketPublicationIT.WITHOUT_ORM,
                "--EBENYRA_CALLER_PLAYER_SHA256=" + sha(PLAYER),
                "--EBENYRA_CALLER_PLAYER_SCOPES=" + stack.tenant + "/" + stack.book);
        return ExperienceQueryApplication.builder()
                .run(java.util.stream.Stream.concat(java.util.Arrays.stream(base), java.util.Arrays.stream(extra))
                        .toArray(String[]::new));
    }

    static List<String> events(ConfigurableApplicationContext experience, CatalogStack stack) {
        return ok(get(experience, PLAYER, "/v1/events" + stack.scopeQuery() + "&limit=50"))
                .body()
                .get("data")
                .valueStream()
                .map(card -> card.get("eventId").asString())
                .toList();
    }

    static CatalogStack.Response markets(ConfigurableApplicationContext experience, CatalogStack stack, UUID event) {
        return get(experience, PLAYER, "/v1/events/" + event + "/markets" + stack.scopeQuery());
    }
}
