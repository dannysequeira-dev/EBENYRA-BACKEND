package com.ebenyra.pricingengine.container;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class PricingEngineApplication {

    /** A distinct config name keeps service configuration separate on shared test classpaths. */
    public static SpringApplicationBuilder builder() {
        return new SpringApplicationBuilder(PricingEngineApplication.class)
                .properties("spring.config.name=pricing-engine");
    }

    public static void main(String[] args) {
        builder().run(args);
    }
}
