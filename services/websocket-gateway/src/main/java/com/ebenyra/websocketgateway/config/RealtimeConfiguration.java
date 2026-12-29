package com.ebenyra.websocketgateway.config;

import com.ebenyra.infrastructure.platform.SelfAuthenticatedPath;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.websocketgateway.adapter.in.web.LiveSocket;
import com.ebenyra.websocketgateway.adapter.in.web.TicketHandshake;
import com.ebenyra.websocketgateway.adapter.out.http.HttpLiveViews;
import com.ebenyra.websocketgateway.application.LiveService;
import com.ebenyra.websocketgateway.application.port.LiveViews;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import tools.jackson.databind.json.JsonMapper;

/** The composition root of the live gateway. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RealtimeProperties.class)
@EnableScheduling
@EnableWebSocket
public class RealtimeConfiguration {

    private static final String PATH = "/v1/realtime";

    @Bean
    LiveViews liveViews(RealtimeProperties properties, JsonMapper json, TransportPolicy transport) {
        return new HttpLiveViews(
                properties.experienceUrl(), properties.token(), properties.deadline(), json, transport);
    }

    @Bean(destroyMethod = "close")
    ExecutorService livePolling() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    LiveService liveService(LiveViews views, ExecutorService livePolling, RealtimeProperties properties) {
        return new LiveService(
                views, Clock.systemUTC(), livePolling, properties.maxConnections(), properties.maxPerBook());
    }

    /** The one path that is authenticated by ticket instead of bearer token. */
    @Bean
    SelfAuthenticatedPath liveHandshake() {
        return new SelfAuthenticatedPath(PATH);
    }

    @Bean
    WebSocketConfigurer liveEndpoint(LiveService live, JsonMapper json, RealtimeProperties properties) {
        return registry -> registry.addHandler(new LiveSocket(live, json), PATH)
                .addInterceptors(new TicketHandshake(live, properties.allowedOrigins()))
                .setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
    }
}
