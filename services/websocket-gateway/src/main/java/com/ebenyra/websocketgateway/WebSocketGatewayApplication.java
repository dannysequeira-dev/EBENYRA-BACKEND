package com.ebenyra.websocketgateway;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class WebSocketGatewayApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(WebSocketGatewayApplication.class)
                .properties("spring.config.name=websocket-gateway");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
