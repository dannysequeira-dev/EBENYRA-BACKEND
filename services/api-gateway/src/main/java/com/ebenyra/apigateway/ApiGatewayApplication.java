package com.ebenyra.apigateway;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class ApiGatewayApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(ApiGatewayApplication.class).properties("spring.config.name=api-gateway");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
