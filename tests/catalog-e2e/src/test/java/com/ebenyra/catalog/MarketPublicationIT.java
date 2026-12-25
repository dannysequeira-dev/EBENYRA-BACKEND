package com.ebenyra.catalog;

import static com.ebenyra.catalog.CatalogStack.OPERATIONS;
import static com.ebenyra.catalog.CatalogStack.get;
import static com.ebenyra.catalog.CatalogStack.ok;
import static com.ebenyra.catalog.CatalogStack.post;
import static com.ebenyra.catalog.CatalogStack.sha;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.marketpublication.MarketPublicationApplication;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/** S14 board commands against the real event owner. */
class MarketPublicationIT {

    private static final String WITHOUT_ORM = "--spring.autoconfigure.exclude="
            + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
            + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration";

    private static CatalogStack stack;
    private static ConfigurableApplicationContext publication;
    private static UUID event;

    @BeforeAll
    static void start() {
        stack = new CatalogStack();
        String code = "B" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        var events = new EventFixtures(stack);
        event = new MarketFixtures(stack).game(events, events.sport(code), code).event();
        publication = publication(CatalogStack.url(stack.events));
    }

    private static ConfigurableApplicationContext publication(String eventsUrl) {
        String scopes = stack.tenant + "/" + stack.book;
        return MarketPublicationApplication.builder()
                .run(CatalogStack.arguments(
                        "market_publication",
                        WITHOUT_ORM,
                        "--EBENYRA_CALLER_OPERATIONS_SHA256=" + sha(OPERATIONS),
                        "--EBENYRA_CALLER_OPERATIONS_SCOPES=" + scopes,
                        "--EBENYRA_EVENTS_URL=" + eventsUrl,
                        "--EBENYRA_EVENTS_TOKEN=synthetic-publication-token",
                        // Publication is proved with real prices in PricingEngineIT.
                        "--EBENYRA_PRICING_URL=http://127.0.0.1:1",
                        "--EBENYRA_PRICING_TOKEN=synthetic-publication-token",
                        "--EBENYRA_MARKETS_URL=" + CatalogStack.url(stack.markets),
                        "--EBENYRA_MARKETS_TOKEN=synthetic-publication-token"));
    }

    @AfterAll
    static void stop() {
        publication.close();
        stack.close();
    }

    private static Map<String, Object> command(String intent, Integer expected) {
        Map<String, Object> command = stack.command("intent", intent);
        if (expected != null) {
            command.put("expectedRevision", expected);
        }
        return command;
    }

    private static CatalogStack.Response set(ConfigurableApplicationContext at, UUID id, Map<String, Object> command) {
        return post(at, OPERATIONS, "/internal/v1/board/events/" + id, command);
    }

    private static tools.jackson.databind.JsonNode view(UUID id) {
        return ok(get(publication, OPERATIONS, "/internal/v1/board/events/" + id + stack.scopeQuery()))
                .body();
    }

    @Test
    void anEventIsOffByDefaultPutOnAtTheSeenRevisionAndTakenOffWithoutItsOwner() {
        assertThat(view(event).get("visibility").asString()).isEqualTo("NONE");

        var on = command("ON_BOARD", 0);
        var receipt = ok(set(publication, event, on)).body();
        assertThat(receipt.get("revision").asInt()).isEqualTo(1);
        assertThat(ok(set(publication, event, on)).body()).isEqualTo(receipt);
        assertThat(view(event).get("visibility").asString()).isEqualTo("SCHEDULE");
        assertThat(set(publication, event, command("ON_BOARD", 0)).code()).isEqualTo("REVISION_CONFLICT");
        var altered = new LinkedHashMap<>(on);
        altered.put("reason", "another reason");
        assertThat(set(publication, event, altered).status()).isEqualTo(409);

        try (var cut = publication("http://127.0.0.1:1")) {
            assertThat(set(cut, event, command("ON_BOARD", 1)).status()).isEqualTo(503);
            ok(set(cut, event, command("OFF_BOARD", null)));
        }
        assertThat(view(event).get("visibility").asString()).isEqualTo("NONE");
        assertThat(view(event).get("revision").asInt()).isEqualTo(2);
        assertThat(CatalogStack.count(
                        "market_publication", "SELECT count(*) FROM outbox_event WHERE tenant_id = ?", stack.tenant))
                .isEqualTo(2);
    }

    @Test
    void anUnknownEventAndAnotherBookAreRefused() {
        assertThat(set(publication, UUID.randomUUID(), command("ON_BOARD", 0)).status())
                .isEqualTo(404);
        var foreign = new LinkedHashMap<>(command("OFF_BOARD", null));
        foreign.put("bookId", UUID.randomUUID());
        assertThat(set(publication, event, foreign).status()).isEqualTo(403);
    }
}
