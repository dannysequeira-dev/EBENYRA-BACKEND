package com.ebenyra.websocketgateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Holds the frames of the gateway to the published schema: the fields each type has, and no other. */
final class PublishedProtocol {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNode DEFINITIONS = JSON.readTree(
                    Path.of("../../specs/011-odds-pricing-realtime/contracts/realtime.v1.schema.json"))
            .get("$defs");

    private PublishedProtocol() {}

    static void check(String text) {
        JsonNode frame = JSON.readTree(text);
        String type = frame.path("type").asString("");
        JsonNode published = DEFINITIONS
                .valueStream()
                .filter(one -> type.equals(
                        one.path("properties").path("type").path("const").asString("")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Unpublished frame " + type));
        fields(frame, published);
        frame.path("entries").forEach(entry -> fields(entry, DEFINITIONS.get("TickerEntry")));
        frame.path("changes").forEach(change -> {
            fields(change, DEFINITIONS.get("Change"));
            if (change.has("markets")) {
                fields(change.get("markets"), DEFINITIONS.get("EventMarkets"));
                change.get("markets").path("data").forEach(market -> fields(market, DEFINITIONS.get("Market")));
            }
        });
    }

    private static void fields(JsonNode value, JsonNode published) {
        List<String> present = new ArrayList<>(value.propertyNames());
        List<String> required =
                published.get("required").valueStream().map(JsonNode::asString).toList();
        assertThat(present).containsAll(required);
        assertThat(published.get("properties").propertyNames()).containsAll(present);
    }
}
