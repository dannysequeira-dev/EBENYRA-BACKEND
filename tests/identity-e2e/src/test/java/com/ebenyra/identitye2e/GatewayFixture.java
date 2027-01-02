package com.ebenyra.identitye2e;

import com.ebenyra.apigateway.ApiGatewayApplication;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

/** The real API gateway in front of the real services, and a browser that holds its cookies itself. */
final class GatewayFixture {

    static final String STAFF_HOST = "staff.synthetic.test";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    record Answer(int status, JsonNode body, List<String> cookies) {
        String code() {
            return body.path("code").asString("");
        }

        String text(String field) {
            return body.path(field).asString("");
        }

        /** The value of a cookie that the answer set, or null. */
        String cookie(String name) {
            return cookies.stream()
                    .filter(cookie -> cookie.startsWith(name + "="))
                    .map(cookie -> cookie.substring(name.length() + 1, cookie.indexOf(';')))
                    .findFirst()
                    .orElse(null);
        }
    }

    private GatewayFixture() {}

    /**
     * What identity.yml lets the gateway ask, by owner. An argument of a test that names the gateway as a presenter
     * replaces the whole entry of the file, so the entry of the file is stated again beside those of the stack.
     */
    static Map<String, List<String>> shippedTargets() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("identity.yml"));
        var targets = new Binder(new MapConfigurationPropertySource(yaml.getObject()))
                .bind("ebenyra.identity.presenters.api-gateway.targets", Bindable.mapOf(String.class, String[].class))
                .get();
        Map<String, List<String>> shipped = new LinkedHashMap<>();
        targets.forEach((owner, permissions) -> shipped.put(owner, List.of(permissions)));
        return shipped;
    }

    static String[] presenting(String... other) {
        List<String> args = new ArrayList<>(List.of(other));
        shippedTargets()
                .forEach((owner, permissions) -> args.add("--ebenyra.identity.presenters[api-gateway].targets[" + owner
                        + "]=" + String.join(",", permissions)));
        return args.toArray(String[]::new);
    }

    /** Without a database of its own: the classpath of the tests holds the drivers of the other services. */
    static ConfigurableApplicationContext start(String identity, String tenancy, String players) {
        List<String> args = new ArrayList<>(List.of(
                "--server.port=0",
                "--management.server.port=0",
                "--logging.level.root=WARN",
                "--spring.main.banner-mode=off",
                "--spring.jmx.enabled=false",
                "--spring.autoconfigure.exclude="
                        + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration,"
                        + "com.ebenyra.infrastructure.dataaccess.DataaccessAutoConfiguration,"
                        + "com.ebenyra.infrastructure.outbox.OutboxAutoConfiguration,"
                        + "com.ebenyra.infrastructure.outbox.InvalidationAutoConfiguration",
                "--ebenyra.transport.insecure-allowed=true",
                "--EBENYRA_CALLER_PLAYER_SHA256=" + TenancyStack.sha("synthetic-legacy-player"),
                "--EBENYRA_CALLER_PLAYER_SCOPES=",
                "--EBENYRA_CALLER_OPERATIONS_SHA256=" + TenancyStack.sha("synthetic-legacy-operations"),
                "--EBENYRA_CALLER_OPERATIONS_SCOPES=",
                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SHA256=" + TenancyStack.sha("synthetic-legacy-partner"),
                "--EBENYRA_CALLER_SYNTHETIC_PROVIDER_SCOPES=",
                "--EBENYRA_EXPERIENCE_URL=http://127.0.0.1:1",
                "--EBENYRA_TRADING_URL=http://127.0.0.1:1",
                "--EBENYRA_PUBLICATION_URL=http://127.0.0.1:1",
                "--EBENYRA_FEED_URL=http://127.0.0.1:1",
                "--EBENYRA_STAFF_HOST=" + STAFF_HOST,
                "--EBENYRA_IDENTITY_URL=" + identity,
                "--EBENYRA_IDENTITY_TOKEN=" + IdentityStack.GATEWAY));
        if (tenancy != null) {
            args.add("--EBENYRA_TENANCY_URL=" + tenancy);
            args.add("--EBENYRA_TENANCY_TOKEN=" + IdentityStack.GATEWAY);
        }
        if (players != null) {
            args.add("--EBENYRA_PLAYERS_URL=" + players);
            args.add("--EBENYRA_PLAYERS_TOKEN=" + IdentityStack.GATEWAY);
        }
        return ApiGatewayApplication.builder().run(args.toArray(String[]::new));
    }

    /**
     * @param body null for a read; a change carries origin and header as a page of the host would
     * @param headers further name and value pairs
     */
    static Answer send(
            ConfigurableApplicationContext gateway,
            String host,
            String path,
            String cookie,
            Map<String, ?> body,
            String... headers) {
        var request = HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + gateway.getEnvironment().getProperty("local.server.port") + path))
                .header("Host", host);
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        if (body != null) {
            request.header("Origin", "http://" + host)
                    .header("Ebenyra-Request", "1")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            TenancyStack.JSON.writeValueAsString(body), StandardCharsets.UTF_8));
        }
        try {
            var answer = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(
                    answer.statusCode(),
                    TenancyStack.JSON.readTree(answer.body().isEmpty() ? "{}" : answer.body()),
                    answer.headers().allValues("Set-Cookie"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
